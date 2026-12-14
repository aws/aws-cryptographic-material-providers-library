// Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package main

import (
	"context"

	"github.com/aws/aws-sdk-go-v2/config"
	"github.com/aws/aws-sdk-go-v2/service/kms"

	mpltypes "github.com/aws/aws-cryptographic-material-providers-library/releases/go/mpl/awscryptographymaterialproviderssmithygeneratedtypes"
	"github.com/aws/smithy-go/encoding/cbor"
)

// createAwsKmsDiscoveryKeyring passes an absent kmsClient to the MPL as a nil
// client and an absent discoveryFilter as a nil filter. In a filter, an absent
// partition reaches the MPL as the empty string, since the Go filter's
// Partition is not a pointer.
func (s *appState) createAwsKmsDiscoveryKeyring(ctx context.Context, m cbor.Map) (cbor.Value, *serverError) {
	r := reqReader{m: m}
	var kmsClient *reqReader
	if r.present("kmsClient") {
		kmsClient = r.structure("kmsClient")
	}
	var discoveryFilter *mpltypes.DiscoveryFilter
	if r.present("discoveryFilter") {
		filter := r.structure("discoveryFilter")
		discoveryFilter = &mpltypes.DiscoveryFilter{}
		if filter.present("accountIds") {
			discoveryFilter.AccountIds = filter.stringList("accountIds")
		}
		if filter.present("partition") {
			discoveryFilter.Partition = filter.str("partition")
		}
		if filter.err != nil {
			r.fail("%v", filter.err)
		}
	}
	var grantTokens []string
	if r.present("grantTokens") {
		grantTokens = r.stringList("grantTokens")
	}
	var region string
	var endpoint *string
	if kmsClient != nil {
		region = kmsClient.str("region")
		if kmsClient.present("endpoint") {
			value := kmsClient.str("endpoint")
			endpoint = &value
		}
		if kmsClient.err != nil {
			r.fail("%v", kmsClient.err)
		}
	}
	if r.err != nil {
		return nil, generic("%v", r.err)
	}

	input := mpltypes.CreateAwsKmsDiscoveryKeyringInput{
		DiscoveryFilter: discoveryFilter,
		GrantTokens:     grantTokens,
	}
	if kmsClient != nil {
		kmsConfig, err := config.LoadDefaultConfig(ctx, config.WithRegion(region))
		if err != nil {
			return nil, generic("load AWS config for %s: %v", region, err)
		}
		input.KmsClient = kms.NewFromConfig(kmsConfig, func(o *kms.Options) {
			o.BaseEndpoint = endpoint
		})
	}
	keyring, err := s.client.CreateAwsKmsDiscoveryKeyring(ctx, input)
	if err != nil {
		return nil, mplFailure(err)
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return cbor.Map{"keyringId": cbor.String(register(s.keyrings, keyring))}, nil
}
