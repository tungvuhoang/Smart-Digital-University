ARG SOURCE_DATE_EPOCH=1797465600
FROM golang:1.27.5-alpine3.25@sha256:bb0124fdd77229d64a02467c0767f5b4f5909e3a16698c50044e5c9c972eddc5 AS build
WORKDIR /src
ENV CGO_ENABLED=0 GOTOOLCHAIN=local
RUN --mount=type=bind,source=ryuk-source.tar.gz,target=/tmp/source.tar.gz \
    echo '7754e8598010a543c015c5d14b10372e15a5a00c68e5e5b81300c2cde4d2f01d  /tmp/source.tar.gz' | sha256sum -c - \
    && tar -xzf /tmp/source.tar.gz --strip-components=1
RUN go mod download && go mod verify
RUN --network=none go build -mod=readonly -buildvcs=false -trimpath -ldflags="-s -w" -o /bin/ryuk . \
    && go version -m /bin/ryuk

FROM scratch
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /bin/ryuk /bin/ryuk
CMD ["/bin/ryuk"]
LABEL org.testcontainers.ryuk=true
