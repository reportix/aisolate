# The AIsolate UI. Build context is the repository root (the npm workspace with libs/ui).
# The image is the same for every install: its server reads the install's addresses from the
# pod's environment at start (AISOLATE_UI_*, docs/configuration.md#clients); a build argument
# changes nothing.
FROM node:26.14.0-alpine3.25@sha256:454d0b047f8c94058fee4e5c4c05c6ff84eb61989321c334cbb6f343f295a9eb AS build
WORKDIR /src
COPY package.json package-lock.json tsconfig.base.json ./
COPY libs/ui/package.json libs/ui/
COPY apps/frontend/package.json apps/frontend/
RUN npm ci
COPY libs/ui libs/ui
COPY apps/frontend apps/frontend
ENV NEXT_TELEMETRY_DISABLED=1
RUN npm run build -w apps/frontend

FROM node:26.14.0-alpine3.25@sha256:454d0b047f8c94058fee4e5c4c05c6ff84eb61989321c334cbb6f343f295a9eb
WORKDIR /app
ENV NODE_ENV=production PORT=3000 HOSTNAME=0.0.0.0 NEXT_TELEMETRY_DISABLED=1
COPY --from=build /src/apps/frontend/.next/standalone ./
COPY --from=build /src/apps/frontend/.next/static ./apps/frontend/.next/static
COPY --from=build /src/apps/frontend/public ./apps/frontend/public
RUN rm -rf node_modules/sharp node_modules/@img
USER node
EXPOSE 3000
CMD ["node", "apps/frontend/server.js"]
