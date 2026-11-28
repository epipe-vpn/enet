package mobile

import (
	"context"
	"errors"

	"github.com/epipe-vpn/enet/internal/api"
	"github.com/epipe-vpn/enet/internal/probe"
)

func RunCheck(target string) (int64, error) {
	res := probe.RunCheck(context.Background(), &api.Check{Target: target})
	if res.Error != "" {
		return 0, errors.New(res.Error)
	}
	return res.DurationMs, nil
}
