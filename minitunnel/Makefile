# Static builds: armv7 (Echo Show, projectors, TV boxes), arm64, and the PC (amd64). No cgo, no prebuilt binaries;
# dependencies are pinned in go.sum. GOTOOLCHAIN=local: never download another Go.
GO := GOTOOLCHAIN=local CGO_ENABLED=0 go
FLAGS := -trimpath -ldflags="-s -w"
# The PC's end in the releases: the same systems as miniha.
PC_TARGETS := linux/amd64 linux/arm64 linux/arm linux/386 freebsd/amd64 freebsd/arm64 openbsd/amd64 openbsd/arm64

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

pc:
	@mkdir -p dist
	@for t in $(PC_TARGETS); do \
		os=$${t%/*}; arch=$${t#*/}; \
		echo "building $$os/$$arch"; \
		GOOS=$$os GOARCH=$$arch GOARM=7 $(GO) build $(FLAGS) -o dist/minitunnel-$$os-$$arch ./cmd/minitunnel || exit 1; \
	done

test:
	GOTOOLCHAIN=local go vet ./... && GOTOOLCHAIN=local go test -timeout 300s ./...

.PHONY: all pc test
