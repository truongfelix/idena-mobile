package mobile

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdsa"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/idena-network/idena-go/crypto"
	"github.com/idena-network/idena-go/crypto/socialmsg"
)

type messagePerson struct {
	priv    *ecdsa.PrivateKey
	address string
}

func messagePeople(t *testing.T, n int) []messagePerson {
	var people []messagePerson
	for i := 0; i < n; i++ {
		key, err := crypto.GenerateKey()
		if err != nil {
			t.Fatal(err)
		}
		people = append(people, messagePerson{key, strings.ToLower(crypto.PubkeyToAddress(key.PublicKey).Hex())})
	}
	return people
}

// participantsJSON lists people as the app passes them: compressed keys for the even ones, uncompressed for the
// others (the node gives either).
func participantsJSON(people ...messagePerson) string {
	var list []messageParticipant
	for i, p := range people {
		key := hex.EncodeToString(crypto.FromECDSAPub(&p.priv.PublicKey))
		if i%2 == 0 {
			key = "0x" + hex.EncodeToString(crypto.CompressPubkey(&p.priv.PublicKey))
		}
		list = append(list, messageParticipant{p.address, key})
	}
	out, _ := json.Marshal(list)
	return string(out)
}

// openBody opens content's body with the message key as the app does (SocialMessageFormat.kt openPrivateMessage).
func openBody(t *testing.T, content, messageKey []byte, sender string) []byte {
	t.Helper()
	count := int(content[35])
	headerLen := 2 + 33 + 1 + count*48 + 32 + 12
	if content[1] == messageKindClear {
		headerLen += count * 20
	} else {
		headerLen += count * 2
	}
	header := content[:headerLen]
	nonce := header[headerLen-12:]
	block, err := aes.NewCipher(messageDerive(messageKey, messageLabel("content key"), 32))
	if err != nil {
		t.Fatal(err)
	}
	gcm, _ := cipher.NewGCM(block)
	senderBytes, _ := hex.DecodeString(sender[2:])
	plain, err := gcm.Open(nil, nonce, content[headerLen:], append(senderBytes, header...))
	if err != nil {
		t.Fatalf("the body does not open: %v", err)
	}
	return plain
}

func TestEncryptMessageOpensForEachParticipantWithTheNodesOpener(t *testing.T) {
	people := messagePeople(t, 3)
	outsider := messagePeople(t, 1)[0]
	plain := []byte(`{"text":"hi"}`)
	for _, kind := range []int{messageKindPrivate, messageKindClear} {
		content, err := EncryptMessage(kind, participantsJSON(people...), plain)
		if err != nil {
			t.Fatal(err)
		}
		if content[0] != 1 || int(content[1]) != kind || content[35] != 3 {
			t.Fatalf("kind %d: header %x", kind, content[:36])
		}
		if kind == messageKindClear && !bytes.Contains(content, crypto.PubkeyToAddress(people[1].priv.PublicKey).Bytes()) {
			t.Fatal("a clear message lists its participants")
		}
		var first []byte
		for i, person := range people {
			key, entries, err := socialmsg.OpenKey(person.priv, content)
			if err != nil {
				t.Fatalf("kind %d participant %d: %v", kind, i, err)
			}
			if len(entries) != 1 || entries[0] != i {
				t.Fatalf("kind %d participant %d opened entries %v", kind, i, entries)
			}
			if first != nil && !bytes.Equal(first, key) {
				t.Fatal("participants open different keys")
			}
			first = key
			if got := openBody(t, content, key, people[0].address); !bytes.Equal(got, plain) {
				t.Fatalf("body %q", got)
			}
		}
		if _, _, err := socialmsg.OpenKey(outsider.priv, content); err == nil {
			t.Fatalf("kind %d: an outsider opened it", kind)
		}
	}
}

func TestEncryptMessageToOneself(t *testing.T) {
	me := messagePeople(t, 1)[0]
	content, err := EncryptMessage(messageKindPrivate, participantsJSON(me, me), []byte(`{"text":"note"}`))
	if err != nil {
		t.Fatal(err)
	}
	_, entries, err := socialmsg.OpenKey(me.priv, content)
	if err != nil || len(entries) != 2 {
		t.Fatalf("entries %v, %v", entries, err)
	}
}

func TestEncryptMessageRefusesWrongParticipants(t *testing.T) {
	people := messagePeople(t, 3)
	plain := []byte(`{"text":"x"}`)
	wrongKey := strings.Replace(participantsJSON(people[0], people[1]), people[1].address, people[2].address, 1)
	upper := strings.Replace(participantsJSON(people[0], people[1]), people[1].address, "0x"+strings.ToUpper(people[1].address[2:]), 1)
	for name, list := range map[string]string{
		"one person":     participantsJSON(people[0]),
		"twice":          participantsJSON(people[0], people[1], people[1]),
		"another's key":  wrongKey,
		"not lowercase":  upper,
		"not JSON":       "[",
		"no participant": "[]",
	} {
		if _, err := EncryptMessage(messageKindPrivate, list, plain); err == nil {
			t.Errorf("%s: encrypted", name)
		}
	}
	if _, err := EncryptMessage(0, participantsJSON(people[0], people[1]), plain); err == nil {
		t.Error("public kind: encrypted (a public message is not)")
	}
	if _, err := EncryptMessage(messageKindPrivate, participantsJSON(people[0], people[1]), nil); err == nil {
		t.Error("empty body: encrypted")
	}
}

// With IDENA_WRITE_MESSAGE_FIXTURE=1, writes messages made here for the app's own unit tests
// (app/src/test/resources/message-format-go.json): its opener checked against this encoder, as against the website's.
func TestWriteMessageFixture(t *testing.T) {
	if os.Getenv("IDENA_WRITE_MESSAGE_FIXTURE") != "1" {
		t.Skip("IDENA_WRITE_MESSAGE_FIXTURE not set")
	}
	people := messagePeople(t, 3)
	type fixture struct {
		Name    string   `json:"name"`
		Content string   `json:"content"`
		Readers []string `json:"readers"`
		Entries [][]int  `json:"entries"`
		Mk      string   `json:"mk"`
		Text    string   `json:"text"`
	}
	var out []fixture
	cases := []struct {
		name   string
		kind   int
		people []messagePerson
		plain  string
	}{
		{"private, three participants", messageKindPrivate, people, `{"participants":["` + people[0].address + `","` + people[1].address + `","` + people[2].address + `"],"text":"hello from the phone"}`},
		{"clear, three participants", messageKindClear, people, `{"text":"hello from the phone"}`},
	}
	for _, c := range cases {
		content, err := EncryptMessage(c.kind, participantsJSON(c.people...), []byte(c.plain))
		if err != nil {
			t.Fatal(err)
		}
		f := fixture{Name: c.name, Content: "0x" + hex.EncodeToString(content), Text: "hello from the phone"}
		for _, p := range c.people {
			key, entries, err := socialmsg.OpenKey(p.priv, content)
			if err != nil {
				t.Fatal(err)
			}
			f.Mk = hex.EncodeToString(key)
			f.Readers = append(f.Readers, p.address)
			f.Entries = append(f.Entries, entries)
		}
		out = append(out, f)
	}
	data, _ := json.MarshalIndent(out, "", "  ")
	path := filepath.Join("..", "..", "app", "src", "test", "resources", "message-format-go.json")
	if err := os.WriteFile(path, append(data, '\n'), 0o644); err != nil {
		t.Fatal(err)
	}
}
