# The AIsolate UI. Build context is the repository root (the npm workspace with libs/ui).
# The image is the same for every install: its server reads the install's addresses from the
# pod's environment at start (AISOLATE_UI_*, docs/configuration.md#clients); a build argument
# changes nothing.
FROM node:26.15.0-alpine3.25@sha256:86e5f875d14818ce8131f24a3e8936c20694140045b8f03b645e60534852424e AS build
WORKDIR /src
COPY package.json package-lock.json tsconfig.base.json ./
COPY libs/ui/package.json libs/ui/
COPY apps/frontend/package.json apps/frontend/
RUN npm ci
COPY libs/ui libs/ui
COPY apps/frontend apps/frontend
ENV NEXT_TELEMETRY_DISABLED=1
RUN npm run build -w apps/frontend

FROM node:26.15.0-alpine3.25@sha256:86e5f875d14818ce8131f24a3e8936c20694140045b8f03b645e60534852424e
WORKDIR /app
ENV NODE_ENV=production PORT=3000 HOSTNAME=0.0.0.0 NEXT_TELEMETRY_DISABLED=1
COPY --from=build /src/apps/frontend/.next/standalone ./
COPY --from=build /src/apps/frontend/.next/static ./apps/frontend/.next/static
COPY --from=build /src/apps/frontend/public ./apps/frontend/public
RUN rm -rf node_modules/sharp node_modules/@img
USER node
EXPOSE 3000
CMD ["node", "apps/frontend/server.js"]
