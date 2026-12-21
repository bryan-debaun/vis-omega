import { createReadStream } from 'node:fs';
import { readFile, stat } from 'node:fs/promises';
import type { ServerResponse } from 'node:http';
import path from 'node:path';
import { pipeline } from 'node:stream/promises';
import { z } from 'zod';

const Release = z.object({
  versionCode: z.int().positive(),
  versionName: z.string().min(1),
  sha256: z.string().regex(/^[0-9a-f]{64}$/),
});
export type Release = z.infer<typeof Release> & { path: string; size: number };

const APP = /^(phone|tv)$/;
const DOWNLOAD = /^\/apps\/((?:phone|tv)-[1-9][0-9]{0,9}\.apk)$/;

const missing = (error: unknown) => (error as NodeJS.ErrnoException).code === 'ENOENT';

export const isApp = (app: string): boolean => APP.test(app);

/** What scripts/publish-apps.sh last put in the folder for this app, or nothing. */
export async function latestRelease(dir: string, app: string): Promise<Release | undefined> {
  try {
    const release = Release.parse(
      JSON.parse(await readFile(path.join(dir, `${app}.json`), 'utf8')),
    );
    const file = `${app}-${release.versionCode}.apk`;
    const { size } = await stat(path.join(dir, file));
    return { ...release, path: `/apps/${file}`, size };
  } catch (error) {
    if (missing(error)) return undefined;
    throw error;
  }
}

/** The file name if this is the address of an APK. Nothing else in the folder can be asked for. */
export const apkName = (url: string | undefined): string | undefined =>
  DOWNLOAD.exec(url ?? '')?.[1];

export async function sendApk(dir: string, name: string, response: ServerResponse): Promise<void> {
  const file = path.join(dir, name);
  try {
    const { size } = await stat(file);
    response.writeHead(200, {
      'content-type': 'application/vnd.android.package-archive',
      'content-length': size,
    });
    await pipeline(createReadStream(file), response);
  } catch (error) {
    // A device that hangs up part way is not worth a log line; it asks again later.
    if (response.headersSent) response.destroy();
    else response.writeHead(missing(error) ? 404 : 500).end();
  }
}
