package server

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"fmt"
	"log/slog"
	"net/http"
	"net/netip"
	"strings"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"

	"github.com/epipe-vpn/enet/internal/api"
)

const checkTimeout = 20 * time.Second

type apiRequest struct {
	Type      string     `json:"type"`
	Target    string     `json:"target"`
	Locations []Location `json:"locations"`
}

type probeView struct {
	Addr       string `json:"addr"`
	AppVersion string `json:"appVersion"`
	OS         string `json:"os"`
	Arch       string `json:"arch"`
	Continent  string `json:"continent"`
	Country    string `json:"country"`
	ASN        uint32 `json:"asn"`
	Network    string `json:"network"`
}

type probesResponse struct {
	Type   string       `json:"type"`
	Probes []*probeView `json:"probes"`
}

type startedResponse struct {
	Type        string `json:"type"`
	RequestID   string `json:"requestId"`
	ProbesCount int    `json:"probesCount"`
}

type reportResponse struct {
	Type      string           `json:"type"`
	RequestID string           `json:"requestId"`
	Probe     *probeView       `json:"probe"`
	Result    *api.CheckResult `json:"result"`
}

func view(info *ProbeInfo) *probeView {
	return &probeView{
		Addr:       info.Addr.String(),
		AppVersion: info.Hello.AppVersion,
		OS:         info.Hello.Os,
		Arch:       info.Hello.Arch,
		Continent:  info.IP.Continent.Code,
		Country:    info.IP.Country.ISOCode,
		ASN:        info.IP.AutonomousSystemNumber,
		Network:    info.IP.AutonomousSystemOrganization,
	}
}

func authorized(r *http.Request, token string) bool {
	h := r.Header.Get("Authorization")
	return token != "" && strings.HasPrefix(h, "Bearer ") &&
		subtle.ConstantTimeCompare([]byte(h[7:]), []byte(token)) == 1
}

func HandleAPI(reg *Registry, token string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !authorized(r, token) {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}

		c, err := websocket.Accept(w, r, nil)
		if err != nil {
			slog.Warn(fmt.Sprintf("api websocket accept from %s: %v", r.RemoteAddr, err))
			return
		}
		defer c.CloseNow()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()

		for {
			var req apiRequest
			if err := wsjson.Read(ctx, c, &req); err != nil {
				return
			}

			switch req.Type {
			case "probes":
				probes := make([]*probeView, 0)
				for _, info := range reg.Select(nil) {
					probes = append(probes, view(info))
				}
				if err := wsjson.Write(ctx, c, probesResponse{"probes", probes}); err != nil {
					return
				}
			case "check":
				id := rand.Text()
				probes := reg.Select(req.Locations)
				err := wsjson.Write(ctx, c, startedResponse{"started", id, len(probes)})
				if err != nil {
					return
				}
				if len(probes) > 0 {
					go runCheck(ctx, reg, c, id, req.Target, probes)
				}
			}
		}
	}
}

func runCheck(ctx context.Context, reg *Registry, c *websocket.Conn, id, target string, probes []*ProbeInfo) {
	results := reg.AddRoute(id, len(probes))

	pending := make(map[netip.Addr]*ProbeInfo, len(probes))
	for _, info := range probes {
		pending[info.Addr] = info
		go func() {
			select {
			case info.Tasks <- &api.Check{Id: id, Target: target}:
			case <-ctx.Done():
			}
		}()
	}

	timer := time.NewTimer(checkTimeout)
	defer timer.Stop()

	for {
		select {
		case rep := <-results:
			delete(pending, rep.Probe.Addr)
			if !writeReport(ctx, c, rep.Probe, rep.Result) {
				reg.DeleteRoute(id)
				return
			}
			if len(pending) == 0 {
				reg.DeleteRoute(id)
				return
			}
		case <-timer.C:
			for _, info := range pending {
				writeReport(ctx, c, info, &api.CheckResult{Id: id, Error: "timeout"})
			}
			reg.DeleteRoute(id)
			return
		case <-ctx.Done():
			reg.DeleteRoute(id)
			return
		}
	}
}

func writeReport(ctx context.Context, c *websocket.Conn, info *ProbeInfo, res *api.CheckResult) bool {
	if err := wsjson.Write(ctx, c, reportResponse{"report", res.Id, view(info), res}); err != nil {
		slog.Warn(fmt.Sprintf("write report %s: %v", res.Id, err))
		return false
	}
	return true
}
