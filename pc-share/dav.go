package main

import (
	"encoding/xml"
	"net/http"
	"net/url"
	"os"
	"path"
	"strings"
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
	d := davResponse{Name: path.Base(p), Length: info.Size(), Type: mediaType(p), Status: "HTTP/1.1 200 OK"}
	if info.IsDir() {
		p = strings.TrimSuffix(p, "/") + "/"
		d.Resource.Collection = &struct{}{}
		d.Length = 0
		d.Type = "httpd/unix-directory"
	}
	d.Href = strings.ReplaceAll((&url.URL{Path: p}).EscapedPath(), "+", "%2B")
	return d
}

func (s *share) propfind(w http.ResponseWriter, r *http.Request, rel string, info os.FileInfo) {
	depth := r.Header.Get("Depth")
	if depth != "0" && depth != "1" {
		http.Error(w, "Depth must be 0 or 1", 403)
		return
	}
	var children []os.DirEntry
	if depth == "1" && info.IsDir() {
		folder, err := s.root.Open(rel)
		if err != nil {
			http.Error(w, "Forbidden", 403)
			return
		}
		defer folder.Close()
		children, err = folder.ReadDir(-1)
		if err != nil {
			http.Error(w, "Forbidden", 403)
			return
		}
	}
	w.Header().Set("Content-Type", "application/xml; charset=utf-8")
	w.WriteHeader(http.StatusMultiStatus)
	w.Write([]byte(xml.Header + `<D:multistatus xmlns:D="DAV:">`))
	enc := xml.NewEncoder(w)
	p := path.Clean(r.URL.Path)
	if enc.Encode(response(p, info)) != nil {
		return
	}
	for _, child := range children {
		if r.Context().Err() != nil {
			return
		}
		childPath := path.Join(p, child.Name())
		_, entry, status := s.lookup(childPath)
		if status == 200 && enc.Encode(response(childPath, entry)) != nil {
			return
		}
	}
	w.Write([]byte("</D:multistatus>"))
}
