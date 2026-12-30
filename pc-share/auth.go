package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"net"
	"net/http"
	"sync"
	"time"
)

const (
	maxIPs      = 4096
	lockTime    = 30 * time.Second
	burstTime   = 2 * time.Second
	maxFailures = 5
)

type guess struct {
	hash [sha256.Size]byte
	at   time.Time
}

type failures struct {
	count   int
	expires time.Time
	recent  [maxFailures]guess
}

type auth struct {
	mu       sync.Mutex
	key      string
	attempts map[string]failures
}

func (a *auth) reset(key string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.key = key
	clear(a.attempts)
}

func (a *auth) check(ip, password string, now time.Time) int {
	a.mu.Lock()
	defer a.mu.Unlock()
	f, tracked := a.attempts[ip]
	if tracked && !now.Before(f.expires) {
		delete(a.attempts, ip)
		f, tracked = failures{}, false
	}
	if f.count >= maxFailures {
		return http.StatusTooManyRequests
	}
	if !tracked && len(a.attempts) >= maxIPs {
		for host, prev := range a.attempts {
			if !now.Before(prev.expires) {
				delete(a.attempts, host)
			}
		}
		if len(a.attempts) >= maxIPs {
			return http.StatusTooManyRequests
		}
	}
	if password != "" && subtle.ConstantTimeCompare([]byte(password), []byte(a.key)) == 1 {
		delete(a.attempts, ip)
		return http.StatusOK
	}
	// Coalesce concurrent requests for the same stale credential, even if
	// other guesses are interleaved. Never extend the burst on a duplicate.
	hash := sha256.Sum256([]byte(password))
	for _, g := range f.recent[:f.count] {
		if g.hash == hash && now.Sub(g.at) < burstTime {
			return http.StatusUnauthorized
		}
	}
	f.recent[f.count] = guess{hash, now}
	f.count++
	f.expires = now.Add(lockTime)
	a.attempts[ip] = f
	if f.count >= maxFailures {
		return http.StatusTooManyRequests
	}
	return http.StatusUnauthorized
}

func (a *auth) isLocked(ip string, now time.Time) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	f := a.attempts[ip]
	return now.Before(f.expires) && f.count >= maxFailures
}

func (a *auth) authorize(w http.ResponseWriter, r *http.Request) bool {
	ip, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		ip = r.RemoteAddr
	}
	// Allow zero-credential OPTIONS identity probes without consuming password attempts.
	if r.Method == "OPTIONS" && r.Header.Get("Authorization") == "" {
		if a.isLocked(ip, time.Now()) {
			w.Header().Set("Retry-After", "30")
			http.Error(w, http.StatusText(http.StatusTooManyRequests), http.StatusTooManyRequests)
			return false
		}
		w.Header().Set("WWW-Authenticate", `Basic realm="AnMusicShare"`)
		http.Error(w, http.StatusText(http.StatusUnauthorized), http.StatusUnauthorized)
		return false
	}
	_, password, _ := r.BasicAuth()
	status := a.check(ip, password, time.Now())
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
