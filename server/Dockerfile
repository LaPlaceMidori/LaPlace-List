# Stage 1: Build stripped LTO Rust binary
FROM rust:1-alpine AS builder
RUN apk add --no-cache musl-dev sqlite-dev pkgconfig
WORKDIR /app
COPY Cargo.toml Cargo.lock ./
COPY src ./src
RUN cargo build --release

# Stage 2: Ultra-minimal Alpine runtime (< 15 MB total image)
FROM alpine:3.21
RUN apk add --no-cache sqlite-libs ca-certificates curl
WORKDIR /app
COPY --from=builder /app/target/release/laplace-server /usr/local/bin/laplace-server
ENV PORT=3721
ENV HOST=0.0.0.0
ENV DATA_DIR=/data
VOLUME ["/data"]
EXPOSE 3721
CMD ["laplace-server"]
