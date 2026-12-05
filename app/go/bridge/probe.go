// Package bridge is the only Go surface exported to Android. It re-exports the
// proxy check from the shared mobile package so the app never talks to xray
// directly and the root module stays untouched.
package bridge

import "github.com/epipe-vpn/enet/mobile"

// RunCheck performs a proxied HTTP check through target and returns the
// measured round-trip in milliseconds.
func RunCheck(target string) (int64, error) {
	return mobile.RunCheck(target)
}
