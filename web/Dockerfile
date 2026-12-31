# Stage 1: Build Vite React SPA
FROM node:22-alpine AS builder
WORKDIR /build
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-audit --no-fund
ARG VITE_DEMO_MODE=false
ENV VITE_DEMO_MODE=${VITE_DEMO_MODE}
COPY web/ .
RUN npm run build

# Stage 2: Nginx static & reverse proxy gateway
FROM nginx:alpine
RUN apk add --no-cache curl
COPY infra/nginx/nginx.conf /etc/nginx/nginx.conf
COPY --from=builder /build/dist /usr/share/nginx/html
EXPOSE 80
HEALTHCHECK --interval=10s --timeout=5s --retries=6 --start-period=5s \
  CMD curl -fsS http://127.0.0.1:80/ || exit 1
CMD ["nginx", "-g", "daemon off;"]
