package server

import (
	"context"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"

	"github.com/coder/websocket"
	"google.golang.org/protobuf/proto"

	"github.com/epipe-vpn/enet/internal/api"
)

const (
	helloTimeout = 10 * time.Second
	writeTimeout = 10 * time.Second
	pingInterval = 10 * time.Second
	pingTimeout  = 10 * time.Second
)

func probeAddr(r *http.Request, cloudflare bool) string {
	if cloudflare {
		if v := r.Header.Get("CF-Connecting-IP"); v != "" {
			return v
		}
		if v := r.Header.Get("X-Forwarded-For"); v != "" {
			first, _, _ := strings.Cut(v, ",")
			return strings.TrimSpace(first)
		}
	}
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	return host
}

func HandleProbe(reg *Registry, cloudflare bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		c, err := websocket.Accept(w, r, nil)
		if err != nil {
			slog.Warn(fmt.Sprintf("websocket accept from %s: %v", r.RemoteAddr, err))
			return
		}
		defer c.CloseNow()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()

		helloCtx, helloCancel := context.WithTimeout(ctx, helloTimeout)
		_, data, err := c.Read(helloCtx)
		helloCancel()
		if err != nil {
			slog.Warn(fmt.Sprintf("read hello from %s: %v", r.RemoteAddr, err))
			return
		}
		var env api.Envelope
		if err := proto.Unmarshal(data, &env); err != nil || env.GetHello() == nil {
			slog.Warn(fmt.Sprintf("protobuf hello from %s: %v", r.RemoteAddr, err))
			return
		}

		host := probeAddr(r, cloudflare)
		addr := netip.MustParseAddr(host)

		info, err := reg.AddProbe(env.GetHello(), addr)
		if err != nil {
			slog.Warn(fmt.Sprintf("probe registration failed for %s: %v", host, err))
			return
		}
		defer reg.DeleteProbe(addr)

		errCh := make(chan error, 1)
		go func() {
			for {
				_, data, err := c.Read(ctx)
				if err != nil {
					errCh <- err
					return
				}
				var env api.Envelope
				if err := proto.Unmarshal(data, &env); err != nil {
					slog.Warn(fmt.Sprintf("protobuf error from %s: %v", addr, err))
					continue
				}
				if res := env.GetResult(); res != nil {
					reg.SubmitResult(info, res)
				}
			}
		}()

		ticker := time.NewTicker(pingInterval)
		defer ticker.Stop()

		for {
			select {
			case err := <-errCh:
				slog.Info(fmt.Sprintf("probe %s disconnected: %v", addr, err))
				return
			case <-ticker.C:
				pingCtx, pingCancel := context.WithTimeout(ctx, pingTimeout)
				err := c.Ping(pingCtx)
				pingCancel()
				if err != nil {
					slog.Warn(fmt.Sprintf("ping probe %s: %v", addr, err))
					return
				}
			case chk := <-info.Tasks:
				out, err := proto.Marshal(&api.Envelope{
					Payload: &api.Envelope_Check{Check: chk},
				})
				if err != nil {
					slog.Error(fmt.Sprintf("encode check for %s: %v", addr, err))
					continue
				}

				writeCtx, writeCancel := context.WithTimeout(ctx, writeTimeout)
				err = c.Write(writeCtx, websocket.MessageBinary, out)
				writeCancel()
				if err != nil {
					slog.Warn(fmt.Sprintf("write check to %s: %v", addr, err))
					return
				}
			}
		}
	}
}
