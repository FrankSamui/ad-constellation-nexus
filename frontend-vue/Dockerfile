FROM node:24-alpine AS build
WORKDIR /workspace
COPY frontend-vue/package.json ./
RUN npm install
COPY frontend-vue ./
RUN npm run build

FROM nginx:1.28-alpine
COPY deployment/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /workspace/dist /usr/share/nginx/html
EXPOSE 80
