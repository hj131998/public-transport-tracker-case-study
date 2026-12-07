# ── Stage 1: Build the React app ─────────────────────────────────────────────
FROM node:20-alpine AS builder

WORKDIR /app

# Install dependencies first so Docker can cache this layer until package*.json changes
COPY package.json package-lock.json* ./
RUN npm ci --silent

COPY . .
RUN npm run build

# ── Stage 2: Serve it with nginx ─────────────────────────────────────────────
FROM nginx:1.25-alpine

# The official image renders /etc/nginx/templates/*.template into /etc/nginx/conf.d/ at start-up,
# substituting ${BACKEND_URL} and ${BACKEND_HOST} from the environment.
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=builder /app/dist /usr/share/nginx/html

# Defaults match docker-compose; Azure overrides both (see deploy/azure/README.md)
ENV BACKEND_URL=http://bff:8080 \
    BACKEND_HOST=bff

EXPOSE 80

HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD wget -qO- http://localhost:80 || exit 1
