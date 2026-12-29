package main

import (
	"crypto/subtle"
	"net"
	"net/http"
	"sync"
	"time"
)

const (
	maxIPs   = 4096
	lockTime = 30 * time.Second
)

type failures struct {
	count   int
	expires time.Time
}

type auth struct {
	key      string
	mu       sync.Mutex
	attempts map[string]failures
}

func (a *auth) check(ip string, valid bool, now time.Time) int {
	a.mu.Lock()
	defer a.mu.Unlock()
	f := a.attempts[ip]
	if !now.Before(f.expires) {
		f = failures{}
	}
	if f.count >= 5 {
		return http.StatusTooManyRequests
	}
	if valid {
		delete(a.attempts, ip)
		return http.StatusOK
	}
	if len(a.attempts) >= maxIPs {
		for host, prev := range a.attempts {
			if !now.Before(prev.expires) {
				delete(a.attempts, host)
			}
		}
		if _, exists := a.attempts[ip]; !exists && len(a.attempts) >= maxIPs {
			return http.StatusTooManyRequests
		}
	}
	f.count++
	f.expires = now.Add(lockTime)
	a.attempts[ip] = f
	if f.count >= 5 {
		return http.StatusTooManyRequests
	}
	return http.StatusUnauthorized
}

func (a *auth) authorize(w http.ResponseWriter, r *http.Request) bool {
	ip, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		ip = r.RemoteAddr
	}
	_, password, ok := r.BasicAuth()
	valid := ok && subtle.ConstantTimeCompare([]byte(password), []byte(a.key)) == 1
	status := a.check(ip, valid, time.Now())
	switch status {
	case http.StatusOK:
		return true
	case http.StatusUnauthorized:
		w.Header().Set("WWW-Authenticate", `Basic realm="AnMusicShare"`)
	case http.StatusTooManyRequests:
		w.Header().Set("Retry-After", "30")
	}
	http.Error(w, http.StatusText(status), status)
	return false
}
