// Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package main

import (
	"syscall"

	"github.com/aws/smithy-go/encoding/cbor"
)

// getProcessCpuTime returns the user plus system CPU time that this server
// process has used, in milliseconds.
func getProcessCpuTime() (cbor.Value, *serverError) {
	var usage syscall.Rusage
	if err := syscall.Getrusage(syscall.RUSAGE_SELF, &usage); err != nil {
		return nil, generic("getrusage: %v", err)
	}
	millis := (usage.Utime.Nano() + usage.Stime.Nano()) / 1_000_000
	return cbor.Map{"cpuTimeMillis": cbor.Uint(uint64(millis))}, nil
}
