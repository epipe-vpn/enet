package main

import (
	"context"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/epipe-vpn/enet/internal/api"
	"github.com/epipe-vpn/enet/internal/server"
)

func main() {
	addr := flag.String("addr", ":80", "listen address")
	mmdb := flag.String("mmdb", "", "path to MaxMind database")
	cloudflare := flag.Bool("cloudflare", false, "take probe IP from CF-Connecting-IP/X-Forwarded-For")
	token := flag.String("token", "", "Bearer token for /api (empty disables the API)")
	flag.Parse()

	slog.SetDefault(slog.New(&prettyHandler{
		level: slog.LevelInfo,
		color: useColor(),
	}))

	slog.Info(fmt.Sprintf("enet server %s", api.Version))

	reg, err := server.NewRegistry(*mmdb)
	if err != nil {
		slog.Error(fmt.Sprintf("open mmdb %s: %v", *mmdb, err))
		os.Exit(1)
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/probe", server.HandleProbe(reg, *cloudflare))
	mux.HandleFunc("/api", server.HandleAPI(reg, *token))

	srv := &http.Server{
		Addr:    *addr,
		Handler: mux,
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	go func() {
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := srv.Shutdown(shutdownCtx); err != nil {
			slog.Warn(fmt.Sprintf("shutdown: %v", err))
		}
	}()

	slog.Info(fmt.Sprintf("listening on %s (cloudflare=%t, api=%t)", *addr, *cloudflare, *token != ""))
	if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		slog.Error(fmt.Sprintf("server failed: %v", err))
		os.Exit(1)
	}
}

// prettyHandler prints compact log lines without key=value noise:
//
//	15:04:05 INF listening on :80 (cloudflare=false, api=true)
type prettyHandler struct {
	mu    sync.Mutex
	level slog.Level
	color bool
}

func (h *prettyHandler) Enabled(_ context.Context, level slog.Level) bool {
	return level >= h.level
}

func (h *prettyHandler) Handle(_ context.Context, record slog.Record) error {
	var b strings.Builder
	b.WriteString(record.Time.Format("15:04:05"))
	b.WriteByte(' ')
	b.WriteString(levelTag(record.Level, h.color))
	b.WriteByte(' ')
	b.WriteString(record.Message)

	record.Attrs(func(attr slog.Attr) bool {
		b.WriteString(" ")
		b.WriteString(attr.Key)
		b.WriteString(": ")
		b.WriteString(attr.Value.String())
		return true
	})
	b.WriteByte('\n')

	h.mu.Lock()
	defer h.mu.Unlock()
	_, err := io.WriteString(os.Stderr, b.String())
	return err
}

func (h *prettyHandler) WithAttrs(_ []slog.Attr) slog.Handler { return h }
func (h *prettyHandler) WithGroup(_ string) slog.Handler      { return h }

func levelTag(level slog.Level, color bool) string {
	var tag, code string
	switch {
	case level >= slog.LevelError:
		tag, code = "ERR", "31"
	case level >= slog.LevelWarn:
		tag, code = "WRN", "33"
	case level >= slog.LevelInfo:
		tag, code = "INF", "32"
	default:
		tag, code = "DBG", "90"
	}
	if !color {
		return tag
	}
	return "\x1b[" + code + "m" + tag + "\x1b[0m"
}

func useColor() bool {
	if os.Getenv("NO_COLOR") != "" {
		return false
	}
	info, err := os.Stderr.Stat()
	return err == nil && info.Mode()&os.ModeCharDevice != 0
}
