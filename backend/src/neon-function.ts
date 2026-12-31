import http from "http";
import { Socket } from "net";
import { createApp } from "./app.js";

const app = createApp();

/**
 * Neon Functions compatible default fetch handler.
 * Bridges standard Web Fetch Request/Response directly into the Express app
 * without opening a listening TCP port or duplicating route/auth logic.
 */
export function createNeonFetchHandler(expressApp: ReturnType<typeof createApp> = app) {
  return async function handleFetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const collapsedPath = url.pathname.replace(/^\/{2,}/, "/");
    const normalizedPath =
      collapsedPath.replace(/^\/(?:(?:functions\/)?bgmcloudapi|api)(?=\/(?:v1\/|health(?:$|\/)))/i, "") || "/";
    const bodyBuffer =
      request.method === "GET" || request.method === "HEAD"
        ? undefined
        : Buffer.from(await request.arrayBuffer());

    return new Promise<Response>((resolve, reject) => {
      const socket = new Socket();
      const req = new http.IncomingMessage(socket);
      req.method = request.method;
      req.url = `${normalizedPath}${url.search}`;
      req.headers = {};
      request.headers.forEach((value, key) => {
        req.headers[key.toLowerCase()] = value;
      });
      if (!req.headers.host) {
        req.headers.host = url.host;
      }
      if (bodyBuffer !== undefined) {
        // Fetch request.arrayBuffer() already decodes gzip/deflate and chunked bodies;
        // stale content-encoding / transfer-encoding / content-length breaks express.json().
        delete req.headers["content-encoding"];
        delete req.headers["transfer-encoding"];
        req.headers["content-length"] = String(bodyBuffer.length);
        req.push(bodyBuffer);
      }
      req.push(null);

    const res = new http.ServerResponse(req);
    const chunks: Buffer[] = [];
    const origWrite = res.write.bind(res);
    const origEnd = res.end.bind(res);

    res.write = ((chunk: unknown, encoding?: unknown, cb?: unknown) => {
      if (chunk) {
        chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk), (encoding as BufferEncoding) || "utf8"));
      }
      if (typeof encoding === "function") encoding();
      else if (typeof cb === "function") cb();
      return true;
    }) as typeof res.write;

    res.end = ((chunk?: unknown, encoding?: unknown, cb?: unknown) => {
      if (chunk) {
        chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk), (encoding as BufferEncoding) || "utf8"));
      }
      const headers = new Headers();
      const rawHeaders = res.getHeaders();
      for (const [k, v] of Object.entries(rawHeaders)) {
        if (v === undefined) continue;
        if (Array.isArray(v)) {
          v.forEach((item) => headers.append(k, String(item)));
        } else {
          headers.set(k, String(v));
        }
      }
      const body = res.statusCode === 204 || res.statusCode === 304 ? null : Buffer.concat(chunks);
      resolve(new Response(body, { status: res.statusCode, headers }));
      if (typeof encoding === "function") encoding();
      else if (typeof cb === "function") cb();
      return res;
    }) as typeof res.end;

      res.on("error", reject);
      // Delegate directly to Express app handler without binding a TCP socket
      void origWrite;
      void origEnd;
      expressApp(req, res);
    });
  };
}

export const handleFetch = createNeonFetchHandler(app);

export default { fetch: handleFetch };
