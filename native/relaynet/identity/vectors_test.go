package identity

import (
	"encoding/hex"
	"encoding/json"
	"os"
	"testing"
)

func TestSharedVectors(t *testing.T) {
	b, err := os.ReadFile("../../../protocol/vectors.json")
	if err != nil {
		t.Fatal(err)
	}
	var v struct {
		Identity struct{ Seed, DeviceID string }
	}
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatal(err)
	}
	seed, _ := hex.DecodeString(v.Identity.Seed)
	id, err := FromSeed(seed)
	if err != nil {
		t.Fatal(err)
	}
	if got := string(id.ID()); got != v.Identity.DeviceID {
		t.Fatalf("got %s, want %s", got, v.Identity.DeviceID)
	}
}
