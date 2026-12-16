package mobile

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdsa"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"math/big"
	"regexp"
	"strings"

	"github.com/idena-network/idena-go/crypto"
)

// Idena Social's private messages of contract v7, in the website's format (idena.social-ui v17 messageFormat.ts,
// version byte 1), as the desktop writes them (message-format.js):
//
//	[1][kind: 1 private, 2 clear][throwaway public key, 33][participant count, 1]
//	[clear kind only: count x participant address, 20]
//	count x ([private kind only: view tag, 2][wrapped message key, 48])
//	[key commitment, 32][nonce, 12][AES-256-GCM body]
//
// The app writes the body (SocialMessageFormat.kt) and opens the messages it gets with the key the node gives
// (social_messageKey); encrypting needs only public keys, but secp256k1, which Android does not have: it is done here.

const (
	messageFormatVersion = 1
	messageKindPrivate   = 1
	messageKindClear     = 2
	maxMessageMembers    = 100
	messageKeyBytes      = 32
	messageNonceBytes    = 12
	messageCommitment    = 32
	messageViewTagBytes  = 2
)

var lowerAddress = regexp.MustCompile(`^0x[0-9a-f]{40}$`)

type messageParticipant struct {
	Address string `json:"address"`
	Pubkey  string `json:"pubkey"`
}

func messageLabel(name string, parts ...[]byte) string {
	info := []byte("idena.social message v1 " + name)
	for _, part := range parts {
		info = append(info, part...)
	}
	return string(info)
}

func messageDerive(secret []byte, info string, n int) []byte {
	key, err := hkdf.Key(sha256.New, secret, nil, info, n)
	if err != nil {
		panic(err) // only for a length above 255 hash sizes
	}
	return key
}

func messageSeal(key, nonce, plain, additional []byte) ([]byte, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	return gcm.Seal(nil, nonce, plain, additional), nil
}

// sharedMessagePoint is priv * pub as a compressed point, as noble's getSharedSecret(…, true) gives it.
func sharedMessagePoint(priv *ecdsa.PrivateKey, pub *ecdsa.PublicKey) ([]byte, error) {
	curve := crypto.S256()
	x, y := curve.ScalarMult(pub.X, pub.Y, priv.D.FillBytes(make([]byte, 32)))
	if x == nil || (x.Sign() == 0 && y.Sign() == 0) {
		return nil, errors.New("not a public key")
	}
	return crypto.CompressPubkey(&ecdsa.PublicKey{Curve: curve, X: new(big.Int).Set(x), Y: new(big.Int).Set(y)}), nil
}

// readParticipants reads participants (JSON [{address, pubkey}], the sender first): each address lowercase, its key
// (hex, compressed or not, "0x" optional) giving that address, every one once but for a message to oneself (the sender
// twice and no one else), 2 to 100 of them.
func readParticipants(participants string) ([]common20, []*ecdsa.PublicKey, error) {
	var list []messageParticipant
	if err := json.Unmarshal([]byte(participants), &list); err != nil {
		return nil, nil, errors.New("participants: not a list")
	}
	if len(list) < 2 || len(list) > maxMessageMembers {
		return nil, nil, errors.New("a message has 1 to 99 recipients")
	}
	seen := map[string]bool{}
	var addresses []common20
	var keys []*ecdsa.PublicKey
	for _, p := range list {
		if !lowerAddress.MatchString(p.Address) {
			return nil, nil, errors.New("not a lowercase address: " + p.Address)
		}
		raw, err := hex.DecodeString(strings.TrimPrefix(p.Pubkey, "0x"))
		if err != nil {
			return nil, nil, errors.New("not a public key for " + p.Address)
		}
		var key *ecdsa.PublicKey
		if len(raw) == 64 {
			raw = append([]byte{4}, raw...)
		}
		if len(raw) == 33 {
			key, err = crypto.DecompressPubkey(raw)
		} else {
			key, err = crypto.UnmarshalPubkey(raw)
		}
		if err != nil || strings.ToLower(crypto.PubkeyToAddress(*key).Hex()) != p.Address {
			return nil, nil, errors.New("not the public key of " + p.Address)
		}
		seen[p.Address] = true
		raw20, _ := hex.DecodeString(p.Address[2:])
		var address common20
		copy(address[:], raw20)
		addresses = append(addresses, address)
		keys = append(keys, key)
	}
	toSelf := len(list) == 2 && list[0].Address == list[1].Address
	if !toSelf && len(seen) != len(list) {
		return nil, nil, errors.New("a participant is named twice")
	}
	return addresses, keys, nil
}

type common20 [20]byte

// EncryptMessage returns the content of a private message of contract v7: kind 1 (private, the recipients hidden) or
// 2 (clear, their addresses in the header), for participants (JSON [{"address", "pubkey"}], the sender first, each
// with the public key its entry is wrapped for: the sender's own too, so that it reads what it sent), with the body
// plain (the UTF-8 JSON the app wrote: {participants, text, …} for kind 1, {text, …} for kind 2).
func EncryptMessage(kind int, participants string, plain []byte) ([]byte, error) {
	if kind != messageKindPrivate && kind != messageKindClear {
		return nil, errors.New("not a private message kind")
	}
	if len(plain) == 0 {
		return nil, errors.New("the message is empty")
	}
	addresses, keys, err := readParticipants(participants)
	if err != nil {
		return nil, err
	}
	messageKey := make([]byte, messageKeyBytes)
	nonce := make([]byte, messageNonceBytes)
	if _, err := rand.Read(messageKey); err != nil {
		return nil, err
	}
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	return encryptMessageWith(kind, addresses, keys, plain, messageKey, nonce, nil)
}

// encryptMessageWith is EncryptMessage with its random values given (throwaway nil: a new one).
func encryptMessageWith(kind int, addresses []common20, keys []*ecdsa.PublicKey, plain, messageKey, nonce []byte, throwaway *ecdsa.PrivateKey) ([]byte, error) {
	if throwaway == nil {
		var err error
		if throwaway, err = crypto.GenerateKey(); err != nil {
			return nil, err
		}
	}
	throwawayKey := crypto.CompressPubkey(&throwaway.PublicKey)
	header := append([]byte{messageFormatVersion, byte(kind)}, throwawayKey...)
	header = append(header, byte(len(keys)))
	if kind == messageKindClear {
		for _, address := range addresses {
			header = append(header, address[:]...)
		}
	}
	for i, key := range keys {
		participantKey := crypto.CompressPubkey(key)
		secret, err := sharedMessagePoint(throwaway, key)
		if err != nil {
			return nil, err
		}
		wrapKey := messageDerive(secret, messageLabel("wrapping key", throwawayKey, participantKey, []byte{byte(i)}), messageKeyBytes)
		wrapped, err := messageSeal(wrapKey, make([]byte, messageNonceBytes), messageKey, nil)
		if err != nil {
			return nil, err
		}
		if kind == messageKindPrivate {
			header = append(header, messageDerive(secret, messageLabel("view tag", throwawayKey, participantKey), messageViewTagBytes)...)
		}
		header = append(header, wrapped...)
	}
	header = append(header, messageDerive(messageKey, messageLabel("key commitment"), messageCommitment)...)
	header = append(header, nonce...)
	contentKey := messageDerive(messageKey, messageLabel("content key"), messageKeyBytes)
	additional := append(append([]byte{}, addresses[0][:]...), header...)
	body, err := messageSeal(contentKey, nonce, plain, additional)
	if err != nil {
		return nil, err
	}
	return append(header, body...), nil
}
