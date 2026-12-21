import { createHash, timingSafeEqual } from 'node:crypto';
import http from 'node:http';
import http2 from 'node:http2';
import type { AddressInfo } from 'node:net';
import { Code, ConnectError, type Interceptor } from '@connectrpc/connect';
import { connectNodeAdapter } from '@connectrpc/connect-node';
import { HubService } from '../gen/visomega/v1/hub_pb.js';
import { apkName, sendApk } from './apps.ts';
import { type Deps, hubService } from './service.ts';

const digest = (text: string) => createHash('sha256').update(text).digest();

type Allowed = (header: string | null | undefined) => boolean;

function allowed(token: string): Allowed {
  const expected = digest(`Bearer ${token}`);
  return (header) => timingSafeEqual(digest(header ?? ''), expected);
}

function requireToken(allow: Allowed): Interceptor {
  return (next) => async (request) => {
    if (!allow(request.header.get('authorization'))) {
      throw new ConnectError('missing or wrong token', Code.Unauthenticated);
    }
    return next(request);
  };
}

export type ServerOptions = Deps & { token: string; host: string; port: number; grpcPort: number };

/**
 * Two ports, because without TLS one Node server cannot speak both HTTP versions: browsers need
 * HTTP/1.1, and standard gRPC needs HTTP/2.
 */
export async function startServer(options: ServerOptions) {
  const stopping = new AbortController();
  const allow = allowed(options.token);
  const handler = connectNodeAdapter({
    routes: (router) => router.service(HubService, hubService(options)),
    interceptors: [requireToken(allow)],
    shutdownSignal: stopping.signal,
    fallback: (request, response) => {
      const apk = request.method === 'GET' ? apkName(request.url) : undefined;
      if (apk) {
        if (allow(request.headers.authorization)) {
          void sendApk(options.appsDir, apk, response as http.ServerResponse);
        } else {
          response.statusCode = 401;
          response.end();
        }
        return;
      }
      response.statusCode = request.url === '/healthz' ? 200 : 404;
      response.end();
    },
  });
  const web = http.createServer(handler);
  const grpc = http2.createServer(handler);
  const sessions = new Set<http2.ServerHttp2Session>();
  grpc.on('session', (session) => {
    sessions.add(session);
    session.on('close', () => sessions.delete(session));
  });

  const listen = (server: http.Server | http2.Http2Server, port: number) =>
    new Promise<number>((resolve, reject) => {
      server.once('error', reject);
      server.listen(port, options.host, () => resolve((server.address() as AddressInfo).port));
    });
  const [port, grpcPort] = await Promise.all([
    listen(web, options.port),
    listen(grpc, options.grpcPort),
  ]);

  const close = async () => {
    stopping.abort(new ConnectError('the hub is stopping', Code.Unavailable));
    const closed = [web, grpc].map((s) => new Promise<void>((done) => s.close(() => done())));
    web.closeIdleConnections();
    for (const session of sessions) session.close();
    await Promise.all(closed);
  };
  return { port, grpcPort, close };
}
