FROM node:24-alpine AS build
RUN npm install --global pnpm@11.20.0
WORKDIR /app/hub
COPY hub/package.json hub/pnpm-lock.yaml hub/pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile
COPY proto ../proto
COPY hub ./
RUN pnpm gen && rm -rf node_modules && pnpm install --frozen-lockfile --prod

FROM node:24-alpine
ENV NODE_ENV=production
WORKDIR /app/hub
COPY --from=build /app/hub ./
USER node
EXPOSE 8080 8081
HEALTHCHECK --interval=10s --timeout=3s --retries=5 CMD wget -q -O /dev/null http://127.0.0.1:8080/healthz || exit 1
CMD ["node", "src/main.ts"]
