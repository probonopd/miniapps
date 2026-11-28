# Static builds: armv7 (Echo Show, projectors, TV boxes), arm64, and the PC (amd64). No cgo, no prebuilt binaries;
# dependencies are pinned in go.sum. GOTOOLCHAIN=local: never download another Go.
GO := GOTOOLCHAIN=local CGO_ENABLED=0 go
FLAGS := -trimpath -ldflags="-s -w"

all: build/minitunnel build/minitunnel-armv7 build/minitunnel-arm64 build/minitunnel-x86_64

build/minitunnel: $(shell find . -name "*.go") go.mod go.sum
	$(GO) build $(FLAGS) -o $@ ./cmd/minitunnel

build/minitunnel-armv7: $(shell find . -name "*.go") go.mod go.sum
	GOOS=linux GOARCH=arm GOARM=7 $(GO) build $(FLAGS) -o $@ ./cmd/minitunnel

build/minitunnel-arm64: $(shell find . -name "*.go") go.mod go.sum
	GOOS=linux GOARCH=arm64 $(GO) build $(FLAGS) -o $@ ./cmd/minitunnel

# x86_64 Android devices (minicall packs it): the same static Linux build as the PC's.
build/minitunnel-x86_64: $(shell find . -name "*.go") go.mod go.sum
	GOOS=linux GOARCH=amd64 $(GO) build $(FLAGS) -o $@ ./cmd/minitunnel

test:
	GOTOOLCHAIN=local go vet ./... && GOTOOLCHAIN=local go test -timeout 300s ./...

.PHONY: all test
