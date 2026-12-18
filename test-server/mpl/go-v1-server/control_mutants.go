// Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

//go:build testserver_mutants

// The mutant switch, in the mutation tool's build only. The tool copies the
// testservermutant package into its copy of releases/go/mpl.

package main

import (
	"io"
	"net/http"
	"strconv"
	"strings"

	"github.com/aws/aws-cryptographic-material-providers-library/releases/go/mpl/testservermutant"
)

func init() {
	setMutant = func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		id, err := strconv.Atoi(strings.TrimSpace(string(body)))
		if err != nil {
			http.Error(w, "bad mutant id: "+err.Error(), http.StatusBadRequest)
			return
		}
		testservermutant.Set(id)
		w.WriteHeader(http.StatusOK)
	}
}
