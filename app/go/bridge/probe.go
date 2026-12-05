// Package bridge is the only Go surface exported to Android (and iOS). It
// performs the proxy check in-process so the app never talks to xray directly,
// and keeps gomobile tooling out of the root module.
package bridge

import (
	"context"
	"errors"

	"github.com/epipe-vpn/enet/internal/api"
	"github.com/epipe-vpn/enet/internal/probe"
)

// RunCheck performs a proxied HTTP check through target and returns the
// measured round-trip in milliseconds.
func RunCheck(target string) (int64, error) {
	res := probe.RunCheck(context.Background(), &api.Check{Target: target})
	if res.Error != "" {
		return 0, errors.New(res.Error)
	}
	return res.DurationMs, nil
}
