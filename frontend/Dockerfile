# Build stage
FROM node:26 AS build

WORKDIR /app

COPY package*.json ./
RUN npm install

COPY . .
RUN npm run build

# Production stage
FROM nginx:alpine

# Default backend configuration for the proxy template
ENV BACKEND_HOST=backend
ENV BACKEND_PORT=7681

# Copy custom nginx configuration template
COPY default.conf.template /etc/nginx/templates/default.conf.template

COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80

CMD ["nginx", "-g", "daemon off;"]
