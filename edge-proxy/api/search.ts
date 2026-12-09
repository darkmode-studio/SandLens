import type { VercelRequest, VercelResponse } from '@vercel/node';

export interface MediaItem {
  id: string;
  title: string;
  thumbUrl: string;
  previewUrl: string;
  fullUrl: string;
  pageUrl: string;
  width: number;
  height: number;
  mime: string;
  source: string;
  author?: string;
  license?: string;
}

export interface SourceHealth {
  source: string;
  status: 'ok' | 'empty' | 'rate_limited' | 'error' | 'unconfigured';
  ms: number;
  count: number;
  detail?: string;
}

const TIMEOUT_MS = 6500;

function isHttps(url: unknown): url is string {
  return typeof url === 'string' && url.startsWith('https://');
}

async function fetchJson(url: string, headers: Record<string, string> = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
  try {
    const res = await fetch(url, {
      headers: {
        'User-Agent': 'SandLensEdge/1.0 (+https://github.com/darkmode-studio/SandLens)',
        Accept: 'application/json',
        ...headers,
      },
      signal: controller.signal,
    });
    if (res.status === 429) throw new Error('RATE_LIMITED');
    if (!res.ok) throw new Error(`HTTP_${res.status}`);
    return await res.json();
  } finally {
    clearTimeout(timer);
  }
}

async function searchOpenverse(q: string, page: number): Promise<MediaItem[]> {
  const url = `https://api.openverse.org/v1/images/?q=${encodeURIComponent(q)}&page=${page}&page_size=20`;
  const data = await fetchJson(url);
  return (data.results ?? [])
    .filter((r: any) => isHttps(r.url))
    .map((r: any) => ({
      id: `ov_${r.id}`,
      title: r.title || q,
      thumbUrl: isHttps(r.thumbnail) ? r.thumbnail : r.url,
      previewUrl: isHttps(r.thumbnail) ? r.thumbnail : r.url,
      fullUrl: r.url,
      pageUrl: isHttps(r.foreign_landing_url) ? r.foreign_landing_url : r.url,
      width: Number(r.width) || 0,
      height: Number(r.height) || 0,
      mime: r.filetype ? `image/${r.filetype}` : 'image/jpeg',
      source: 'Openverse',
      author: r.creator || undefined,
      license: r.license || undefined,
    }));
}

async function searchWikimedia(q: string, page: number): Promise<MediaItem[]> {
  const offset = (page - 1) * 20;
  const url =
    `https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search` +
    `&gsrnamespace=6&gsrsearch=${encodeURIComponent(q)}&gsrlimit=20&gsroffset=${offset}` +
    `&prop=imageinfo&iiprop=url|size|mime&iiurlwidth=600`;
  const data = await fetchJson(url);
  const pages = Object.values(data?.query?.pages ?? {}) as any[];
  return pages
    .map((p) => {
      const info = p.imageinfo?.[0];
      if (!isHttps(info?.url) || !info.mime?.startsWith('image/')) return null;
      const thumb = isHttps(info.thumburl) ? info.thumburl : info.url;
      return {
        id: `wm_${p.pageid}`,
        title: String(p.title || q).replace(/^File:/, ''),
        thumbUrl: thumb,
        previewUrl: thumb,
        fullUrl: info.url,
        pageUrl: isHttps(info.descriptionurl) ? info.descriptionurl : info.url,
        width: Number(info.width) || 0,
        height: Number(info.height) || 0,
        mime: info.mime,
        source: 'Wikimedia',
      } as MediaItem;
    })
    .filter((x): x is MediaItem => x !== null);
}

async function searchPexels(q: string, page: number, key?: string): Promise<MediaItem[]> {
  if (!key) throw new Error('UNCONFIGURED');
  const url = `https://api.pexels.com/v1/search?query=${encodeURIComponent(q)}&page=${page}&per_page=20`;
  const data = await fetchJson(url, { Authorization: key });
  return (data.photos ?? [])
    .filter((p: any) => isHttps(p.src?.original || p.src?.large2x))
    .map((p: any) => {
      const full = p.src?.original || p.src?.large2x;
      const thumb = isHttps(p.src?.medium) ? p.src.medium : full;
      return {
        id: `px_${p.id}`,
        title: p.alt || q,
        thumbUrl: thumb,
        previewUrl: isHttps(p.src?.large) ? p.src.large : thumb,
        fullUrl: full,
        pageUrl: isHttps(p.url) ? p.url : full,
        width: Number(p.width) || 0,
        height: Number(p.height) || 0,
        mime: 'image/jpeg',
        source: 'Pexels',
        author: p.photographer || undefined,
      };
    });
}

async function searchUnsplash(q: string, page: number, key?: string): Promise<MediaItem[]> {
  if (!key) throw new Error('UNCONFIGURED');
  const url = `https://api.unsplash.com/search/photos?query=${encodeURIComponent(q)}&page=${page}&per_page=20`;
  const data = await fetchJson(url, { Authorization: `Client-ID ${key}` });
  return (data.results ?? [])
    .filter((p: any) => isHttps(p.urls?.raw || p.urls?.full))
    .map((p: any) => {
      const full = p.urls?.raw || p.urls?.full;
      const thumb = isHttps(p.urls?.small) ? p.urls.small : full;
      return {
        id: `us_${p.id}`,
        title: p.alt_description || p.description || q,
        thumbUrl: thumb,
        previewUrl: isHttps(p.urls?.regular) ? p.urls.regular : thumb,
        fullUrl: full,
        pageUrl: isHttps(p.links?.html) ? p.links.html : full,
        width: Number(p.width) || 0,
        height: Number(p.height) || 0,
        mime: 'image/jpeg',
        source: 'Unsplash',
        author: p.user?.name || undefined,
      };
    });
}

async function searchPixabay(q: string, page: number, key?: string): Promise<MediaItem[]> {
  if (!key) throw new Error('UNCONFIGURED');
  const url = `https://pixabay.com/api/?key=${encodeURIComponent(key)}&q=${encodeURIComponent(q)}&page=${page}&per_page=20&image_type=photo&safesearch=true`;
  const data = await fetchJson(url);
  return (data.hits ?? [])
    .filter((p: any) => isHttps(p.largeImageURL || p.webformatURL))
    .map((p: any) => {
      const full = p.largeImageURL || p.webformatURL;
      const thumb = isHttps(p.previewURL) ? p.previewURL : full;
      return {
        id: `pb_${p.id}`,
        title: p.tags || q,
        thumbUrl: thumb,
        previewUrl: isHttps(p.webformatURL) ? p.webformatURL : thumb,
        fullUrl: full,
        pageUrl: isHttps(p.pageURL) ? p.pageURL : full,
        width: Number(p.imageWidth) || 0,
        height: Number(p.imageHeight) || 0,
        mime: 'image/jpeg',
        source: 'Pixabay',
        author: p.user || undefined,
      };
    });
}

async function searchGoogleCse(q: string, page: number, key?: string, cx?: string): Promise<MediaItem[]> {
  if (!key || !cx) throw new Error('UNCONFIGURED');
  const start = (page - 1) * 10 + 1;
  const url = `https://www.googleapis.com/customsearch/v1?key=${encodeURIComponent(key)}&cx=${encodeURIComponent(cx)}&q=${encodeURIComponent(q)}&searchType=image&num=10&start=${start}`;
  const data = await fetchJson(url);
  return (data.items ?? [])
    .filter((it: any) => isHttps(it.link))
    .map((it: any, idx: number) => ({
      id: `gcse_${start}_${idx}`,
      title: it.title || q,
      thumbUrl: isHttps(it.image?.thumbnailLink) ? it.image.thumbnailLink : it.link,
      previewUrl: isHttps(it.image?.thumbnailLink) ? it.image.thumbnailLink : it.link,
      fullUrl: it.link,
      pageUrl: isHttps(it.image?.contextLink) ? it.image.contextLink : it.link,
      width: Number(it.image?.width) || 0,
      height: Number(it.image?.height) || 0,
      mime: it.mime || 'image/jpeg',
      source: 'Google CSE',
    }));
}

export default async function handler(req: VercelRequest, res: VercelResponse) {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, OPTIONS');
  if (req.method === 'OPTIONS') return res.status(204).end();
  if (req.method !== 'GET') return res.status(405).json({ error: 'Method not allowed' });

  const q = String(req.query.q ?? '').trim();
  const page = Math.max(1, Number(req.query.page ?? 1) || 1);
  if (!q) {
    return res.status(400).json({ error: 'Missing query parameter q' });
  }

  const providers: Array<{ name: string; run: () => Promise<MediaItem[]> }> = [
    { name: 'Openverse', run: () => searchOpenverse(q, page) },
    { name: 'Wikimedia', run: () => searchWikimedia(q, page) },
    { name: 'Pexels', run: () => searchPexels(q, page, process.env.PEXELS_API_KEY) },
    { name: 'Unsplash', run: () => searchUnsplash(q, page, process.env.UNSPLASH_ACCESS_KEY) },
    { name: 'Pixabay', run: () => searchPixabay(q, page, process.env.PIXABAY_API_KEY) },
    { name: 'Google CSE', run: () => searchGoogleCse(q, page, process.env.GOOGLE_CSE_KEY, process.env.GOOGLE_CSE_CX) },
  ];

  const settled = await Promise.all(
    providers.map(async (p) => {
      const t0 = Date.now();
      try {
        const items = await p.run();
        const health: SourceHealth = {
          source: p.name,
          status: items.length > 0 ? 'ok' : 'empty',
          ms: Date.now() - t0,
          count: items.length,
        };
        return { items, health };
      } catch (err: any) {
        const msg = String(err?.message || 'error');
        const status: SourceHealth['status'] =
          msg === 'UNCONFIGURED' ? 'unconfigured' : msg === 'RATE_LIMITED' ? 'rate_limited' : 'error';
        const health: SourceHealth = {
          source: p.name,
          status,
          ms: Date.now() - t0,
          count: 0,
          detail: status === 'unconfigured' ? undefined : msg,
        };
        return { items: [] as MediaItem[], health };
      }
    })
  );

  const seen = new Set<string>();
  const results: MediaItem[] = [];
  for (const s of settled) {
    for (const item of s.items) {
      if (!seen.has(item.fullUrl)) {
        seen.add(item.fullUrl);
        results.push(item);
      }
    }
  }

  if (results.length > 0) {
    res.setHeader('Cache-Control', 's-maxage=300, stale-while-revalidate=600');
  } else {
    res.setHeader('Cache-Control', 'no-store');
  }

  return res.status(200).json({
    query: q,
    page,
    count: results.length,
    results,
    health: settled.map((s) => s.health),
  });
}
