// Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

// Materials cache handlers: create a cache of any type, and call its four
// operations on encryption materials.

package main

import (
	"context"
	"errors"
	"math"

	mpltypes "github.com/aws/aws-cryptographic-material-providers-library/releases/go/mpl/awscryptographymaterialproviderssmithygeneratedtypes"
	"github.com/aws/smithy-go/encoding/cbor"
)

// createCryptographicMaterialsCache creates the model's CacheType when the
// request has one, or else a Default cache of entryCapacity.
func (s *appState) createCryptographicMaterialsCache(ctx context.Context, m cbor.Map) (cbor.Value, *serverError) {
	r := reqReader{m: m}
	var cacheType mpltypes.CacheType
	if r.present("cache") {
		cacheType = cacheTypeFromWire(r.structure("cache"), &r)
	} else {
		cacheType = &mpltypes.CacheTypeMemberDefault{
			Value: mpltypes.DefaultCache{EntryCapacity: r.int32("entryCapacity")},
		}
	}
	if r.err != nil {
		return nil, generic("%v", r.err)
	}
	cache, err := s.client.CreateCryptographicMaterialsCache(ctx, mpltypes.CreateCryptographicMaterialsCacheInput{
		Cache: cacheType,
	})
	if err != nil {
		return nil, mplError(err.Error())
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return cbor.Map{"cacheId": cbor.String(register(s.caches, cache))}, nil
}

// cacheTypeFromWire reads the model's CacheType union: exactly one member is set.
func cacheTypeFromWire(w *reqReader, parent *reqReader) mpltypes.CacheType {
	if w.err != nil {
		return nil
	}
	if len(w.m) != 1 {
		parent.fail("cache must set exactly one member")
		return nil
	}
	var cacheType mpltypes.CacheType
	switch {
	case w.present("Default"):
		c := w.structure("Default")
		cacheType = &mpltypes.CacheTypeMemberDefault{
			Value: mpltypes.DefaultCache{EntryCapacity: c.int32("entryCapacity")},
		}
		w.adopt(c)
	case w.present("No"):
		cacheType = &mpltypes.CacheTypeMemberNo{Value: mpltypes.NoCache{}}
	case w.present("SingleThreaded"):
		c := w.structure("SingleThreaded")
		cacheType = &mpltypes.CacheTypeMemberSingleThreaded{Value: mpltypes.SingleThreadedCache{
			EntryCapacity:        c.int32("entryCapacity"),
			EntryPruningTailSize: c.optionalInt32("entryPruningTailSize"),
		}}
		w.adopt(c)
	case w.present("MultiThreaded"):
		c := w.structure("MultiThreaded")
		cacheType = &mpltypes.CacheTypeMemberMultiThreaded{Value: mpltypes.MultiThreadedCache{
			EntryCapacity:        c.int32("entryCapacity"),
			EntryPruningTailSize: c.optionalInt32("entryPruningTailSize"),
		}}
		w.adopt(c)
	case w.present("StormTracking"):
		c := w.structure("StormTracking")
		storm := mpltypes.StormTrackingCache{
			EntryCapacity:        c.int32("entryCapacity"),
			EntryPruningTailSize: c.optionalInt32("entryPruningTailSize"),
			GracePeriod:          c.int32("gracePeriod"),
			GraceInterval:        c.int32("graceInterval"),
			FanOut:               c.int32("fanOut"),
			InFlightTTL:          c.int32("inFlightTTL"),
			SleepMilli:           c.int32("sleepMilli"),
		}
		if c.present("timeUnits") {
			units := lookupEnum(c, "timeUnits", map[string]mpltypes.TimeUnits{
				"Seconds":      mpltypes.TimeUnitsSeconds,
				"Milliseconds": mpltypes.TimeUnitsMilliseconds,
			})
			storm.TimeUnits = &units
		}
		cacheType = &mpltypes.CacheTypeMemberStormTracking{Value: storm}
		w.adopt(c)
	default:
		w.fail("unknown cache member")
	}
	if w.err != nil {
		parent.fail("member cache: %v", w.err)
	}
	return cacheType
}

func (s *appState) cache(m cbor.Map) (mpltypes.ICryptographicMaterialsCache, *serverError) {
	return lookup(s, s.caches, m, "cacheId")
}

func (s *appState) putCacheEntry(m cbor.Map) (cbor.Value, *serverError) {
	cache, serr := s.cache(m)
	if serr != nil {
		return nil, serr
	}
	r := reqReader{m: m}
	materials := r.structure("materials")
	encryption := s.encryptionMaterialsFromWire(materials.structure("Encryption"), &r)
	input := mpltypes.PutCacheEntryInput{
		Identifier:   r.bytes("identifier"),
		Materials:    &mpltypes.MaterialsMemberEncryption{Value: encryption},
		CreationTime: r.int64("creationTime"),
		ExpiryTime:   r.int64("expiryTime"),
		MessagesUsed: r.optionalInt32("messagesUsed"),
		BytesUsed:    r.optionalInt32("bytesUsed"),
	}
	r.adopt(materials)
	if r.err != nil {
		return nil, generic("%v", r.err)
	}
	if err := cache.PutCacheEntry(input); err != nil {
		return nil, mplError(err.Error())
	}
	return cbor.Map{}, nil
}

// getCacheEntry answers a miss, which the MPL reports as EntryDoesNotExist,
// with a response that has no entry.
func (s *appState) getCacheEntry(m cbor.Map) (cbor.Value, *serverError) {
	cache, serr := s.cache(m)
	if serr != nil {
		return nil, serr
	}
	r := reqReader{m: m}
	identifier := r.bytes("identifier")
	if r.err != nil {
		return nil, generic("%v", r.err)
	}
	output, err := cache.GetCacheEntry(mpltypes.GetCacheEntryInput{Identifier: identifier})
	var miss mpltypes.EntryDoesNotExist
	if errors.As(err, &miss) {
		return cbor.Map{}, nil
	}
	if err != nil {
		return nil, mplError(err.Error())
	}
	encryption, ok := output.Materials.(*mpltypes.MaterialsMemberEncryption)
	if !ok {
		return nil, generic("the cache entry holds materials other than encryption materials")
	}
	wire, serr := encryptionMaterialsToWire(encryption.Value)
	if serr != nil {
		return nil, serr
	}
	// The MPL's PositiveLong and PositiveInteger are never negative.
	if output.CreationTime < 0 || output.ExpiryTime < 0 || output.MessagesUsed < 0 || output.BytesUsed < 0 {
		return nil, generic("the cache entry has a negative time or usage")
	}
	return cbor.Map{"entry": cbor.Map{
		"materials":    cbor.Map{"Encryption": wire},
		"creationTime": cbor.Uint(uint64(output.CreationTime)),
		"expiryTime":   cbor.Uint(uint64(output.ExpiryTime)),
		"messagesUsed": cbor.Uint(uint64(output.MessagesUsed)),
		"bytesUsed":    cbor.Uint(uint64(output.BytesUsed)),
	}}, nil
}

func (s *appState) deleteCacheEntry(m cbor.Map) (cbor.Value, *serverError) {
	cache, serr := s.cache(m)
	if serr != nil {
		return nil, serr
	}
	r := reqReader{m: m}
	identifier := r.bytes("identifier")
	if r.err != nil {
		return nil, generic("%v", r.err)
	}
	if err := cache.DeleteCacheEntry(mpltypes.DeleteCacheEntryInput{Identifier: identifier}); err != nil {
		return nil, mplError(err.Error())
	}
	return cbor.Map{}, nil
}

func (s *appState) updateUsageMetadata(m cbor.Map) (cbor.Value, *serverError) {
	cache, serr := s.cache(m)
	if serr != nil {
		return nil, serr
	}
	r := reqReader{m: m}
	input := mpltypes.UpdateUsageMetadataInput{
		Identifier: r.bytes("identifier"),
		BytesUsed:  r.int32("bytesUsed"),
	}
	if r.err != nil {
		return nil, generic("%v", r.err)
	}
	if err := cache.UpdateUsageMetadata(input); err != nil {
		return nil, mplError(err.Error())
	}
	return cbor.Map{}, nil
}

// int32 reads an Integer member.
func (r *reqReader) int32(key string) int32 {
	n := r.int64(key)
	if n < math.MinInt32 || n > math.MaxInt32 {
		r.fail("member %s is not an Integer: %d", key, n)
		return 0
	}
	return int32(n)
}

// optionalInt32 reads an Integer member, or nil when absent.
func (r *reqReader) optionalInt32(key string) *int32 {
	if !r.present(key) {
		return nil
	}
	n := r.int32(key)
	return &n
}

// adopt keeps the first error of a reader for a nested structure.
func (r *reqReader) adopt(nested *reqReader) {
	if nested.err != nil {
		r.fail("%v", nested.err)
	}
}
