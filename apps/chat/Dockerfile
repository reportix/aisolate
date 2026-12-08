# The AIsolate chat, a demo AIsolate client; the chart installs it as platform.chat (headless or not).
# Build context is the repository root (the npm workspace). The image is the same for every install:
# its server reads the install's addresses from the pod's environment at start (AISOLATE_CHAT_*,
# docs/configuration.md#clients); a build argument changes nothing.
FROM node:26.14.0-alpine3.25@sha256:454d0b047f8c94058fee4e5c4c05c6ff84eb61989321c334cbb6f343f295a9eb AS build
WORKDIR /src
COPY package.json package-lock.json tsconfig.base.json ./
COPY libs/ui/package.json libs/ui/
COPY apps/chat/package.json apps/chat/
RUN npm ci
COPY libs/ui libs/ui
COPY apps/chat apps/chat
ENV NEXT_TELEMETRY_DISABLED=1
RUN npm run build -w apps/chat

FROM node:26.14.0-alpine3.25@sha256:454d0b047f8c94058fee4e5c4c05c6ff84eb61989321c334cbb6f343f295a9eb
WORKDIR /app
ENV NODE_ENV=production PORT=3000 HOSTNAME=0.0.0.0 NEXT_TELEMETRY_DISABLED=1
COPY --from=build /src/apps/chat/.next/standalone ./
COPY --from=build /src/apps/chat/.next/static ./apps/chat/.next/static
COPY --from=build /src/apps/chat/public ./apps/chat/public
RUN rm -rf node_modules/sharp node_modules/@img
USER node
EXPOSE 3000
CMD ["node", "apps/chat/server.js"]
