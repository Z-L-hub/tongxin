#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$ROOT"

NPM_CONFIG_REGISTRY=https://registry.npmjs.org/
export NPM_CONFIG_REGISTRY

npm ci
npm prune --omit=dev

rm -rf dist
mkdir -p dist
cp server.js run.sh package*.json dist/
cp -R node_modules dist/node_modules
chmod +x dist/run.sh
