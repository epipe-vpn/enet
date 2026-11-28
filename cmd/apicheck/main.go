package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"time"

	"github.com/coder/websocket"
)

type location struct {
	Continent string `json:"continent,omitempty"`
	Country   string `json:"country,omitempty"`
	ASN       uint32 `json:"asn,omitempty"`
	Network   string `json:"network,omitempty"`
}

type request struct {
	Type      string     `json:"type"`
	Target    string     `json:"target,omitempty"`
	Locations []location `json:"locations,omitempty"`
}

type probe struct {
	Addr       string `json:"addr"`
	AppVersion string `json:"appVersion"`
	OS         string `json:"os"`
	Arch       string `json:"arch"`
	Continent  string `json:"continent"`
	Country    string `json:"country"`
	ASN        uint32 `json:"asn"`
	Network    string `json:"network"`
}

type response struct {
	Type        string  `json:"type"`
	RequestID   string  `json:"requestId"`
	ProbesCount int     `json:"probesCount"`
	Probe       *probe  `json:"probe"`
	Probes      []probe `json:"probes"`
	Result      *struct {
		ID         string `json:"id"`
		DurationMs int64  `json:"duration_ms"`
		Error      string `json:"error"`
	} `json:"result"`
}

func main() {
	server := flag.String("server", "127.0.0.1:8080", "server host:port")
	token := flag.String("token", "", "API bearer token")
	insecure := flag.Bool("insecure", false, "connect over ws:// instead of wss://")
	list := flag.Bool("list", false, "list available probes")
	target := flag.String("target", "", "proxy target")
	continent := flag.String("continent", "", "filter by continent code")
	country := flag.String("country", "", "filter by country code")
	asn := flag.Uint("asn", 0, "filter by ASN")
	network := flag.String("network", "", "filter by AS network name")
	timeout := flag.Duration("timeout", 60*time.Second, "check timeout")
	flag.Parse()

	if !*list && *target == "" {
		flag.Usage()
		os.Exit(2)
	}

	ctx, cancel := context.WithTimeout(context.Background(), *timeout)
	defer cancel()

	scheme := "wss"
	if *insecure {
		scheme = "ws"
	}
	var opts *websocket.DialOptions
	if *token != "" {
		opts = &websocket.DialOptions{
			HTTPHeader: http.Header{
				"Authorization": {"Bearer " + *token},
			},
		}
	}
	conn, _, err := websocket.Dial(ctx, scheme+"://"+*server+"/api", opts)
	if err != nil {
		log.Fatal(err)
	}
	defer conn.CloseNow()

	if *list {
		send(ctx, conn, request{Type: "probes"})
		resp := readResponse(ctx, conn, "probes")
		for _, p := range resp.Probes {
			fmt.Printf("%-15s %-2s %-2s AS%-6d %-30s %s\n", p.Addr, p.Continent, p.Country, p.ASN, p.Network, p.AppVersion)
		}
		return
	}

	req := request{Type: "check", Target: *target}
	if *continent != "" || *country != "" || *asn != 0 || *network != "" {
		req.Locations = []location{{Continent: *continent, Country: *country, ASN: uint32(*asn), Network: *network}}
	}
	send(ctx, conn, req)

	started := readResponse(ctx, conn, "started")
	if started.ProbesCount == 0 {
		fmt.Println("no probes matched")
		os.Exit(1)
	}

	failed := false
	for range started.ProbesCount {
		resp := readResponse(ctx, conn, "report")
		if resp.Probe == nil || resp.Result == nil {
			log.Fatalf("malformed report: missing probe or result")
		}
		fmt.Printf("%s %s %s AS%d %s: %dms %s\n",
			resp.Probe.Addr, resp.Probe.Continent, resp.Probe.Country, resp.Probe.ASN, resp.Probe.Network,
			resp.Result.DurationMs, resp.Result.Error)
		if resp.Result.Error != "" {
			failed = true
		}
	}
	if failed {
		os.Exit(1)
	}
}

func send(ctx context.Context, c *websocket.Conn, v any) {
	data, err := json.Marshal(v)
	if err != nil {
		log.Fatal(err)
	}
	if err := c.Write(ctx, websocket.MessageText, data); err != nil {
		log.Fatal(err)
	}
}

func readResponse(ctx context.Context, c *websocket.Conn, want string) response {
	_, data, err := c.Read(ctx)
	if err != nil {
		log.Fatal(err)
	}
	var resp response
	if err := json.Unmarshal(data, &resp); err != nil {
		log.Fatal(err)
	}
	if resp.Type != want {
		log.Fatalf("unexpected response type %q, want %q", resp.Type, want)
	}
	return resp
}
