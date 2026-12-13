/**
 * openapk-tv 自建 GitHub 中转 Worker（来源：ziyuanhuishequ/release-downloader，已审查）
 * ------------------------------------------------------------------
 * 一个 Worker 覆盖 fetch_art.py 的全部请求：raw 素材 / API tree / codeload 整树 / release 资产。
 * 用法：在本域名后接完整目标地址，例如
 *   https://<你的域名>/https://raw.githubusercontent.com/o/r/main/README.md
 *
 * fetch_art.py 侧：设 OPENAPK_RELAY=https://<你的域名> 即优先走这里，
 * 不通时自动回退公共代理（gh-proxy.org / cors.isteed.cc），再回退原始直连。
 *
 * 部署（Cloudflare 免费额度 10 万次/天）：
 *   1. wrangler login
 *   2. 编辑 wrangler.toml 的 name（决定 workers.dev 子域名）
 *   3. wrangler deploy
 *   4. 强烈建议在 Settings → Domains & Routes 绑自己的域名：
 *      workers.dev 在国内不稳定，自有域名才是免梯子的稳妥方案。
 *
 * 安全：ALLOW 白名单防止被当公开代理白嫖；不要往里加无关域名。
 */

const ALLOW = new Set([
  'github.com',
  'www.github.com',
  'gist.github.com',
  'api.github.com',
  'codeload.github.com',
  'raw.githubusercontent.com',
  'objects.githubusercontent.com',
  'release-assets.githubusercontent.com',
  'avatars.githubusercontent.com',
  'user-images.githubusercontent.com',
  'github.githubassets.com',
  'collector.github.com'
]);

const USAGE = `openapk-tv GitHub relay 已就绪。

用法：在本域名后面接完整目标地址，例如
  /https://raw.githubusercontent.com/owner/repo/main/README.md
  /https://api.github.com/repos/owner/repo/git/trees/HEAD?recursive=1

设到 fetch_art.py：OPENAPK_RELAY=https://<本域名>`;

export default {
  async fetch(request) {
    const u = new URL(request.url);

    if (request.method === 'OPTIONS') {
      return new Response(null, {
        status: 204,
        headers: {
          'access-control-allow-origin': '*',
          'access-control-allow-methods': 'GET,HEAD,POST,OPTIONS',
          'access-control-allow-headers': '*',
          'access-control-max-age': '86400'
        }
      });
    }

    if (u.pathname === '/' || u.pathname === '/index.html') {
      return new Response(USAGE, { headers: { 'content-type': 'text/plain; charset=utf-8' } });
    }

    // /https://github.com/xxx  ->  目标地址
    const m = u.pathname.match(/^\/(https?:\/\/[^/]+)(\/.*)?$/);
    if (!m) {
      return new Response('地址格式不对。应该是 /https://raw.githubusercontent.com/o/r/main/README.md',
        { status: 400, headers: { 'content-type': 'text/plain; charset=utf-8' } });
    }

    let target;
    try {
      target = new URL(m[1] + (m[2] || '/') + u.search);
    } catch (e) {
      return new Response('目标地址不合法', { status: 400 });
    }

    if (!ALLOW.has(target.hostname)) {
      return new Response('不允许中转这个域名：' + target.hostname, { status: 403 });
    }

    const h = new Headers(request.headers);
    ['host', 'cf-connecting-ip', 'cf-ipcountry', 'cf-ray', 'cf-visitor', 'x-forwarded-proto', 'x-real-ip']
      .forEach(function (k) { h.delete(k); });
    h.set('host', target.hostname);

    const isBodyless = request.method === 'GET' || request.method === 'HEAD';
    let res;
    try {
      res = await fetch(target.toString(), {
        method: request.method,
        headers: h,
        redirect: 'manual',
        body: isBodyless ? undefined : request.body
      });
    } catch (e) {
      return new Response('上游连接失败：' + (e && e.message), { status: 502 });
    }

    const rh = new Headers(res.headers);
    ['content-security-policy', 'content-security-policy-report-only',
     'strict-transport-policy', 'strict-transport-security', 'alt-svc', 'set-cookie']
      .forEach(function (k) { rh.delete(k); });

    // Workers 自动解压上游内容，原始长度对不上
    if (res.headers.get('content-encoding')) {
      rh.delete('content-encoding');
      rh.delete('content-length');
    }

    // 跳到 github.com 的地址改写成 /https:// 形式，别跳出加速通道
    const loc = rh.get('location');
    if (loc) {
      try {
        const abs = new URL(loc, target);
        if (ALLOW.has(abs.hostname)) rh.set('location', '/' + abs.toString());
      } catch (e) { /* 保持原样 */ }
    }

    // 打标：fetch_art.py 自检时可确认请求确实经过了自建 relay
    rh.set('x-openapk-relay', 'hit');

    return new Response(res.body, {
      status: res.status,
      statusText: res.statusText,
      headers: rh
    });
  }
};
