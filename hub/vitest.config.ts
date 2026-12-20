import { defineConfig } from 'vitest/config';

// The first run may have to download the Postgres image.
export default defineConfig({ test: { include: ['test/**/*.test.ts'], hookTimeout: 120_000 } });
