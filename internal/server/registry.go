package server

import (
	"fmt"
	"log/slog"
	"net/netip"
	"sync"

	"github.com/oschwald/maxminddb-golang/v2"

	"github.com/epipe-vpn/enet/internal/api"
)

type MMDBEntry struct {
	AnonymousIP struct {
		IsAnonymous       bool `maxminddb:"is_anonymous"`
		IsAnonymousVPN    bool `maxminddb:"is_anonymous_vpn"`
		IsHostingProvider bool `maxminddb:"is_hosting_provider"`
		IsPublicProxy     bool `maxminddb:"is_public_proxy"`
		IsTorExitNode     bool `maxminddb:"is_tor_exit_node"`
	} `maxminddb:"anonymous_ip"`

	AutonomousSystemNumber       uint32 `maxminddb:"autonomous_system_number"`
	AutonomousSystemOrganization string `maxminddb:"autonomous_system_organization"`

	Continent struct {
		Code      string            `maxminddb:"code"`
		GeonameID uint32            `maxminddb:"geoname_id"`
		Names     map[string]string `maxminddb:"names"`
	} `maxminddb:"continent"`

	Country struct {
		GeonameID uint32            `maxminddb:"geoname_id"`
		ISOCode   string            `maxminddb:"iso_code"`
		Names     map[string]string `maxminddb:"names"`
	} `maxminddb:"country"`

	HasAnonymousIP bool `maxminddb:"has_anonymous_ip"`

	RegisteredCountry struct {
		GeonameID uint32            `maxminddb:"geoname_id"`
		ISOCode   string            `maxminddb:"iso_code"`
		Names     map[string]string `maxminddb:"names"`
	} `maxminddb:"registered_country"`

	RIR string `maxminddb:"rir"`
}

type ProbeInfo struct {
	Addr  netip.Addr
	Hello *api.Hello
	IP    MMDBEntry
	Tasks chan *api.Check
}

type Report struct {
	Probe  *ProbeInfo
	Result *api.CheckResult
}

type Location struct {
	Continent string `json:"continent"`
	Country   string `json:"country"`
	ASN       uint32 `json:"asn"`
	Network   string `json:"network"`
}

type Registry struct {
	mmdb   *maxminddb.Reader
	Probes sync.Map // addr -> *ProbeInfo
	routes sync.Map // test id -> chan *Report
}

func NewRegistry(mmdbPath string) (*Registry, error) {
	db, err := maxminddb.Open(mmdbPath)
	if err != nil {
		return nil, err
	}
	return &Registry{
		mmdb: db,
	}, nil
}

func (reg *Registry) AddProbe(hello *api.Hello, addr netip.Addr) (*ProbeInfo, error) {
	var ip MMDBEntry
	if err := reg.mmdb.Lookup(addr).Decode(&ip); err != nil {
		return nil, fmt.Errorf("failed to lookup probe ip: %w", err)
	}

	info := &ProbeInfo{
		Addr:  addr,
		Hello: hello,
		IP:    ip,
		Tasks: make(chan *api.Check, 64),
	}

	if _, loaded := reg.Probes.LoadOrStore(addr.String(), info); loaded {
		return nil, fmt.Errorf("probe has already been registered")
	}

	slog.Info(fmt.Sprintf(
		"probe registered: %s, %s %s/%s, %s AS%d %q",
		addr,
		hello.AppVersion,
		hello.Os,
		hello.Arch,
		ip.Country.ISOCode,
		ip.AutonomousSystemNumber,
		ip.AutonomousSystemOrganization,
	))
	return info, nil
}

func (reg *Registry) DeleteProbe(addr netip.Addr) {
	if _, ok := reg.Probes.LoadAndDelete(addr.String()); ok {
		slog.Info(fmt.Sprintf("probe deleted: %s", addr))
	}
}

func (reg *Registry) Select(locations []Location) []*ProbeInfo {
	var probes []*ProbeInfo
	reg.Probes.Range(func(_, value any) bool {
		info := value.(*ProbeInfo)
		if matches(locations, info) {
			probes = append(probes, info)
		}
		return true
	})
	return probes
}

func matches(locations []Location, info *ProbeInfo) bool {
	if len(locations) == 0 {
		return true
	}
	for _, loc := range locations {
		if (loc.Continent == "" || loc.Continent == info.IP.Continent.Code) &&
			(loc.Country == "" || loc.Country == info.IP.Country.ISOCode) &&
			(loc.ASN == 0 || loc.ASN == info.IP.AutonomousSystemNumber) &&
			(loc.Network == "" || loc.Network == info.IP.AutonomousSystemOrganization) {
			return true
		}
	}
	return false
}

func (reg *Registry) AddRoute(id string, size int) <-chan *Report {
	reports := make(chan *Report, size)
	reg.routes.Store(id, reports)
	return reports
}

func (reg *Registry) DeleteRoute(id string) {
	reg.routes.Delete(id)
}

func (reg *Registry) SubmitResult(probe *ProbeInfo, res *api.CheckResult) {
	value, ok := reg.routes.Load(res.Id)
	if !ok {
		slog.Warn(fmt.Sprintf("dropping unexpected result %q", res.Id))
		return
	}
	value.(chan *Report) <- &Report{Probe: probe, Result: res}
}
