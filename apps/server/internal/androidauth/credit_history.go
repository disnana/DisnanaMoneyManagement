package androidauth

import (
	"encoding/json"
	"errors"
	"net/http"

	"github.com/disnana/dmm/server/internal/credits"
)

const creditHistoryPath = "/v1/credits/history"

func (n *Node) creditHistory(w http.ResponseWriter, r *http.Request) {
	raw, err := read(w, r, 512)
	s, authErr := n.access(r.Context(), bearer(r))
	if err != nil || authErr != nil || !n.accept(r, raw, s) {
		rejectAuth(w, authErr)
		return
	}
	var page struct {
		Cursor string `json:"cursor"`
	}
	if json.Unmarshal(raw, &page) != nil || page.Cursor == "" {
		reject(w, 400)
		return
	}
	history, err := n.cfg.CreditHistory(r.Context(), s.subject, page.Cursor, credits.AndroidHistoryPageSize)
	switch {
	case errors.Is(err, credits.ErrInvalidHistoryCursor):
		reject(w, 400)
	case err != nil:
		reject(w, 503)
	default:
		jsonReply(w, 200, struct {
			credits.HistoryPage
			ThroughAt int64 `json:"through_at_ms,omitempty"`
		}{history, history.ThroughAt})
	}
}
