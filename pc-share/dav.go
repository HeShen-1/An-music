package main

import (
	"bytes"
	"encoding/xml"
	"errors"
	"io"
	"net/http"
	"net/url"
	"os"
	"path"
	"strings"
)

const (
	maxPropfindBodyBytes = 16 << 10
	maxPropfindChildren  = 5000
	maxPropfindBytes     = 3_900_000
	propfindReadBatch    = 256
)

type davResponse struct {
	XMLName  xml.Name `xml:"D:response"`
	Href     string   `xml:"D:href"`
	Name     string   `xml:"D:propstat>D:prop>D:displayname"`
	Length   int64    `xml:"D:propstat>D:prop>D:getcontentlength"`
	Type     string   `xml:"D:propstat>D:prop>D:getcontenttype"`
	Resource struct {
		Collection *struct{} `xml:"D:collection,omitempty"`
	} `xml:"D:propstat>D:prop>D:resourcetype"`
	Status string `xml:"D:propstat>D:status"`
}

func response(p string, info os.FileInfo) davResponse {
	d := davResponse{Name: path.Base(p), Type: mediaType(p), Status: "HTTP/1.1 200 OK"}
	if info == nil || info.IsDir() {
		p = strings.TrimSuffix(p, "/") + "/"
		d.Resource.Collection = &struct{}{}
		d.Type = "httpd/unix-directory"
	} else {
		d.Length = info.Size()
	}
	d.Href = strings.ReplaceAll((&url.URL{Path: p}).EscapedPath(), "+", "%2B")
	return d
}

func (s *share) propfind(w http.ResponseWriter, r *http.Request, box *sandbox, rel string, info os.FileInfo) {
	if r.Body != nil {
		limited := http.MaxBytesReader(w, r.Body, maxPropfindBodyBytes)
		if _, err := io.Copy(io.Discard, limited); err != nil {
			var maxErr *http.MaxBytesError
			if errors.As(err, &maxErr) {
				http.Error(w, "Request Entity Too Large", http.StatusRequestEntityTooLarge)
				return
			}
		}
	}
	depth := r.Header.Get("Depth")
	if depth != "0" && depth != "1" {
		http.Error(w, "Depth must be 0 or 1", 403)
		return
	}
	var parent *os.Root
	var folder *os.File
	var aliases []string
	if depth == "1" && box == nil {
		aliases = s.active()
	} else if depth == "1" && info.IsDir() {
		var err error
		parent, err = box.root.OpenRoot(rel)
		if err != nil {
			http.Error(w, "Forbidden", 403)
			return
		}
		defer parent.Close()
		folder, err = parent.Open(".")
		if err != nil {
			http.Error(w, "Forbidden", 403)
			return
		}
		defer folder.Close()
	}
	w.Header().Set("Content-Type", "application/xml; charset=utf-8")
	w.WriteHeader(http.StatusMultiStatus)
	header := []byte(xml.Header + `<D:multistatus xmlns:D="DAV:">`)
	footer := []byte("</D:multistatus>")
	if _, err := w.Write(header); err != nil {
		return
	}
	written := len(header) + len(footer)
	var itemBuf bytes.Buffer
	writeEntry := func(entry davResponse) (ok bool, stop bool) {
		itemBuf.Reset()
		if xml.NewEncoder(&itemBuf).Encode(entry) != nil {
			return false, true
		}
		if written+itemBuf.Len() > maxPropfindBytes {
			return false, true
		}
		if _, err := w.Write(itemBuf.Bytes()); err != nil {
			return false, true
		}
		written += itemBuf.Len()
		return true, false
	}

	p := path.Clean(r.URL.Path)
	if ok, _ := writeEntry(response(p, info)); !ok {
		return
	}
	for _, name := range aliases {
		if ok, _ := writeEntry(response("/"+name, nil)); !ok {
			break
		}
	}
	if folder != nil {
		emitted := 0
		for emitted < maxPropfindChildren {
			if r.Context().Err() != nil {
				return
			}
			batch, err := folder.ReadDir(propfindReadBatch)
			for _, child := range batch {
				if r.Context().Err() != nil {
					return
				}
				if emitted >= maxPropfindChildren {
					break
				}
				childPath := path.Join(p, child.Name())
				entry, status := box.evalChild(parent, rel, child.Name())
				if status == 200 {
					ok, stop := writeEntry(response(childPath, entry))
					if !ok || stop {
						emitted = maxPropfindChildren
						break
					}
					emitted++
				}
			}
			if err != nil {
				if !errors.Is(err, io.EOF) {
					return
				}
				break
			}
		}
	}
	w.Write(footer)
}
