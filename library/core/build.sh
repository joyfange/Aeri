#!/bin/bash

# Round 26: upstream builds LibExclaveCore with Go 1.27.5 since 0.17.80 (crypto/tls key share change).
# The workflows here still install Go 1.27.4, so let the go command fetch 1.27.5 when the local one is older.
export GOTOOLCHAIN=go1.27.5+auto

CGO_LDFLAGS="-Wl,-z,max-page-size=16384" gomobile bind -v -androidapi 21 -trimpath -ldflags="-s -buildid=" -tags="with_clash" "github.com/exclavenetwork/libexclavecore" || exit 1

proj=../../app/libs
if [ -d $proj ]; then
  cp -vf libexclavecore.aar $proj
fi
