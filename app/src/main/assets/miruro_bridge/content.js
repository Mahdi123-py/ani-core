(function () {
  "use strict";

  const BRIDGE_NAME = "miruro_bridge";
  const MIRURO_BASE_DOMAIN = "miruro.cx";

  const ALLOWED_CATEGORY_PREFIXES = [
    "/browse",
    "/trending",
    "/popular",
    "/top-rated",
    "/top-airing",
    "/airing",
    "/recently-added",
    "/recently-updated",
    "/latest",
    "/latest-episodes",
    "/upcoming",
    "/completed",
    "/finished",
    "/movies",
    "/seasonal",
    "/schedule",
    "/most-watched",
    "/most-favorite",
    "/ova",
    "/ona",
    "/specials",
    "/search"
  ];

  const BADGE_ONLY_RE = /^(sub|dub|raw|hd|sd|fhd|4k|tv|movie|ova|ona|special|specials|music|new|hot|top|#?\d+|ep\.?\s*\d+(?:\s*\/\s*\d+)?|\d+\s*eps?|\d+(?:\.\d+)?\s*(?:\/\s*10|%)?)$/i;

  function isMiruroHostname(hostname) {
    if (!hostname) return false;
    const h = hostname.toLowerCase();
    return h === MIRURO_BASE_DOMAIN || h.endsWith("." + MIRURO_BASE_DOMAIN);
  }

  function isAllowedPageLocation() {
    return window.location.protocol === "https:" && isMiruroHostname(window.location.hostname);
  }

  function normalizePathname(rawPath) {
    const p = String(rawPath || "/").trim();
    if (!p || p === "/") return "/";
    return p.endsWith("/") ? p.slice(0, -1) : p;
  }

  function isHomePath(pathname) {
    const p = normalizePathname(pathname).toLowerCase();
    return p === "/" || p === "/home" || p === "/en" || p === "/en/home";
  }

  function isChallengePage(title, html) {
    const t = String(title || "").toLowerCase();
    if (
      t.includes("just a moment") ||
      t.includes("attention required") ||
      t.includes("checking your browser") ||
      t.includes("verify you are human") ||
      t.includes("security check") ||
      t.includes("ddos protection")
    ) {
      return true;
    }
    const sample = String(html || "").slice(0, 12000).toLowerCase();
    return (
      sample.includes("<title>just a moment") ||
      sample.includes("<title>attention required! | cloudflare</title>") ||
      sample.includes("challenges.cloudflare.com/turnstile") ||
      sample.includes("_cf_chl_opt")
    );
  }

  function hasItemsMarker(html) {
    const text = String(html || "");
    return /(?:^|[,{;>(\s])(?:"items"|'items'|items)\s*:\s*\[/.test(text);
  }

  function hasZeroResultsText(bodyText) {
    const text = String(bodyText || "").toLowerCase();
    return (
      text.includes("no results found") ||
      text.includes("no anime found") ||
      text.includes("nothing found")
    );
  }

  function isPlaceholderUrl(raw) {
    if (!raw) return true;
    const lower = String(raw).trim().toLowerCase();
    return (
      !lower ||
      lower.startsWith("data:") ||
      lower.startsWith("blob:") ||
      lower.startsWith("javascript:") ||
      lower.startsWith("about:") ||
      lower.includes("blank.gif") ||
      lower.includes("spacer.gif")
    );
  }

  function resolveAbsoluteMiruroOrMediaUrl(raw) {
    if (isPlaceholderUrl(raw)) return "";
    const trimmed = String(raw).trim().replace(/^['"]|['"]$/g, "");
    if (isPlaceholderUrl(trimmed)) return "";
    try {
      const normalized = trimmed.startsWith("//") ? "https:" + trimmed : trimmed;
      const parsed = new URL(normalized, window.location.href);
      if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return "";
      return parsed.href;
    } catch (_e) {
      return "";
    }
  }

  function resolveSameOriginMiruroUrl(raw) {
    if (!raw) return "";
    const trimmed = String(raw).trim();
    if (!trimmed || trimmed.startsWith("#") || trimmed.toLowerCase().startsWith("javascript:")) {
      return "";
    }
    try {
      const parsed = new URL(trimmed, window.location.origin);
      if (parsed.protocol !== "https:" || !isMiruroHostname(parsed.hostname)) return "";
      return parsed.href;
    } catch (_e) {
      return "";
    }
  }

  function isAllowedCategoryUrl(rawUrl) {
    const resolved = resolveSameOriginMiruroUrl(rawUrl);
    if (!resolved) return "";
    try {
      const parsed = new URL(resolved);
      const path = normalizePathname(parsed.pathname).toLowerCase();
      if (isHomePath(path)) return "";
      if (path.startsWith("/watch/") || path.startsWith("/anime/") || path.startsWith("/info/") || path.startsWith("/title/")) {
        return "";
      }
      if (path.startsWith("/cdn-cgi/")) return "";
      if (path === "/search") {
        // Only treat /search as a category link when it uses filter/sort params (not an arbitrary text query)
        const q = (parsed.searchParams.get("q") || parsed.searchParams.get("query") || "").trim();
        if (q) return "";
        const hasFilter = Array.from(parsed.searchParams.keys()).some((k) => {
          const lk = k.toLowerCase();
          return (
            lk === "sort" ||
            lk === "order" ||
            lk === "status" ||
            lk === "season" ||
            lk === "format" ||
            lk === "type" ||
            lk === "year" ||
            lk === "genre" ||
            lk === "category" ||
            lk === "filter"
          );
        });
        return hasFilter ? parsed.href : "";
      }
      const matchesPrefix = ALLOWED_CATEGORY_PREFIXES.some(
        (prefix) => prefix !== "/search" && (path === prefix || path.startsWith(prefix + "/"))
      );
      return matchesPrefix ? parsed.href : "";
    } catch (_e) {
      return "";
    }
  }

  function pickBestFromSrcset(srcset) {
    if (!srcset) return "";
    let bestUrl = "";
    let bestWeight = -1;
    const parts = String(srcset).split(",");
    for (let i = 0; i < parts.length; i++) {
      const entry = parts[i].trim();
      if (!entry) continue;
      const tokens = entry.split(/\s+/);
      const url = tokens[0] || "";
      if (isPlaceholderUrl(url)) continue;
      const desc = (tokens[1] || "").toLowerCase();
      let weight = 1;
      if (desc.endsWith("w")) {
        weight = parseFloat(desc.slice(0, -1)) || 0;
      } else if (desc.endsWith("x")) {
        weight = (parseFloat(desc.slice(0, -1)) || 1) * 500;
      }
      if (weight > bestWeight) {
        bestWeight = weight;
        bestUrl = url;
      }
    }
    return bestUrl;
  }

  function extractBgUrl(el) {
    if (!el || !window.getComputedStyle) return "";
    try {
      const bg = window.getComputedStyle(el).backgroundImage || "";
      const match = bg.match(/url\((['"]?)(.*?)\1\)/i);
      if (match && match[2]) {
        return resolveAbsoluteMiruroOrMediaUrl(match[2]);
      }
    } catch (_e) {
      return "";
    }
    return "";
  }

  function extractPosterUrl(anchor, img) {
    if (img) {
      const candidates = [
        img.currentSrc,
        img.getAttribute("src"),
        img.getAttribute("data-src"),
        img.getAttribute("data-lazy-src"),
        img.getAttribute("data-original"),
        img.getAttribute("data-url"),
        img.getAttribute("data-image"),
        pickBestFromSrcset(img.getAttribute("srcset")),
        pickBestFromSrcset(img.getAttribute("data-srcset"))
      ];
      for (let i = 0; i < candidates.length; i++) {
        const resolved = resolveAbsoluteMiruroOrMediaUrl(candidates[i]);
        if (resolved) return resolved;
      }
    }

    const pictureSource = anchor.querySelector("picture source[srcset]");
    if (pictureSource) {
      const resolved = resolveAbsoluteMiruroOrMediaUrl(pickBestFromSrcset(pictureSource.getAttribute("srcset")));
      if (resolved) return resolved;
    }

    const bgSelf = extractBgUrl(anchor);
    if (bgSelf) return bgSelf;

    const styledChild = anchor.querySelector('[style*="background-image"]');
    if (styledChild) {
      const bgChild = extractBgUrl(styledChild);
      if (bgChild) return bgChild;
    }

    return "";
  }

  function extractAnimeIdFromHref(href) {
    try {
      const parsed = new URL(href, window.location.origin);
      if (parsed.origin !== window.location.origin) return "";
      const parts = parsed.pathname.split("/").filter(Boolean);
      const prefixes = ["watch", "anime", "info", "title"];
      for (let p = 0; p < prefixes.length; p++) {
        const idx = parts.indexOf(prefixes[p]);
        if (idx !== -1 && idx + 1 < parts.length) {
          const candidate = decodeURIComponent(parts[idx + 1]).trim();
          if (candidate && candidate.toLowerCase() !== "x") {
            return candidate;
          }
        }
      }
      return "";
    } catch (_e) {
      return "";
    }
  }

  function isLikelyBadgeText(text) {
    const t = String(text || "").replace(/\s+/g, " ").trim();
    if (!t || t.length < 2) return true;
    return BADGE_ONLY_RE.test(t);
  }

  function pickCardTitle(anchor, img) {
    const directCandidates = [
      anchor.getAttribute("title"),
      anchor.getAttribute("aria-label"),
      img ? img.getAttribute("alt") : ""
    ];
    for (let i = 0; i < directCandidates.length; i++) {
      const val = String(directCandidates[i] || "").replace(/\s+/g, " ").trim();
      if (val && val.length >= 2 && val.length <= 160 && !isLikelyBadgeText(val)) {
        return val;
      }
    }

    const titleNodes = anchor.querySelectorAll(
      'h1, h2, h3, h4, [class*="title"], [class*="name"], [data-title]'
    );
    for (let i = 0; i < titleNodes.length; i++) {
      const node = titleNodes[i];
      const txt = String(node.getAttribute("data-title") || node.textContent || "")
        .replace(/\s+/g, " ")
        .trim();
      if (txt && txt.length >= 2 && txt.length <= 160 && !isLikelyBadgeText(txt)) {
        return txt;
      }
    }

    const textNodes = anchor.querySelectorAll("p, span, div");
    let bestFallback = "";
    for (let i = 0; i < textNodes.length; i++) {
      const el = textNodes[i];
      if (el.children.length > 0) continue;
      const txt = String(el.textContent || "").replace(/\s+/g, " ").trim();
      if (!txt || txt.length > 160 || isLikelyBadgeText(txt)) continue;
      if (txt.length > bestFallback.length) {
        bestFallback = txt;
      }
    }
    if (bestFallback) return bestFallback;

    const raw = String(anchor.textContent || "").replace(/\s+/g, " ").trim();
    if (raw && raw.length >= 2 && raw.length <= 160 && !isLikelyBadgeText(raw)) {
      return raw;
    }
    return "";
  }

  function extractOptionalCardMeta(anchor) {
    let rating = 0;
    let episodes = 0;
    let year = "";

    const rawScore = anchor.getAttribute("data-score") || anchor.getAttribute("data-rating") || "";
    const parsedScore = parseFloat(rawScore);
    if (!isNaN(parsedScore) && parsedScore > 0) {
      rating = parsedScore > 10 ? parsedScore / 10 : parsedScore;
      if (rating > 10) rating = 0;
    }

    const rawText = String(anchor.textContent || "");
    if (!episodes) {
      const epMatch = rawText.match(/\b(?:ep(?:isode)?\.?\s*)(\d{1,4})\b/i);
      if (epMatch) {
        const epNum = parseInt(epMatch[1], 10);
        if (!isNaN(epNum) && epNum > 0 && epNum < 5000) {
          episodes = epNum;
        }
      }
    }
    const yearMatch = rawText.match(/\b(19[6-9]\d|20[0-3]\d)\b/);
    if (yearMatch) {
      year = yearMatch[1];
    }

    return { rating, episodes, year };
  }

  function queryAnimeAnchors(root) {
    if (!root || !root.querySelectorAll) return [];
    const selector = 'a[href*="/watch/"], a[href*="/anime/"], a[href*="/info/"], a[href*="/title/"]';
    return Array.from(root.querySelectorAll(selector));
  }

  function extractCardFromAnchor(a) {
    const href = a.getAttribute("href") || "";
    const showId = extractAnimeIdFromHref(href);
    if (!showId) return null;

    const img = a.querySelector("img");
    const title = pickCardTitle(a, img);
    if (!title) return null;

    const poster = extractPosterUrl(a, img);
    const meta = extractOptionalCardMeta(a);
    return {
      id: showId,
      title: title,
      poster: poster,
      rating: meta.rating,
      episodes: meta.episodes,
      year: meta.year
    };
  }

  function extractCardsFromContainer(container, limit) {
    const maxItems = limit || 30;
    const anchors = queryAnimeAnchors(container);
    const seenIds = new Set();
    const items = [];
    for (let i = 0; i < anchors.length; i++) {
      const a = anchors[i];
      if (container === document && a.closest("header, nav, footer")) continue;
      const card = extractCardFromAnchor(a);
      if (!card || seenIds.has(card.id)) continue;
      seenIds.add(card.id);
      items.push(card);
      if (items.length >= maxItems) break;
    }
    return items;
  }

  function extractDomSearchItems() {
    const path = normalizePathname(window.location.pathname).toLowerCase();
    if (!path.startsWith("/search")) {
      return [];
    }
    const main = document.querySelector("main") || document;
    return extractCardsFromContainer(main, 36);
  }

  function extractDomListingItems() {
    const path = normalizePathname(window.location.pathname).toLowerCase();
    if (isHomePath(path) || path.startsWith("/watch/")) {
      return [];
    }
    const main = document.querySelector("main") || document;
    return extractCardsFromContainer(main, 36);
  }

  function cleanHeadingText(raw) {
    return String(raw || "")
      .replace(/\b(view all|see all|show more|see more|view more|more|explore all)\b/gi, "")
      .replace(/[›»→>]+$/g, "")
      .replace(/\s+/g, " ")
      .trim();
  }

  function isLikelySectionHeading(text) {
    if (!text || text.length < 3 || text.length > 52) return false;
    const lower = text.toLowerCase();
    const blocked = [
      "miruro",
      "home",
      "search",
      "login",
      "sign in",
      "sign up",
      "register",
      "watch now",
      "continue watching",
      "my list",
      "watchlist",
      "menu",
      "navigation",
      "filters",
      "filter",
      "genres",
      "settings",
      "profile",
      "account",
      "copyright",
      "disclaimer",
      "terms",
      "privacy"
    ];
    return !blocked.includes(lower);
  }

  function findViewAllUrl(headerScope, sectionContainer) {
    const scopes = [headerScope, sectionContainer].filter(Boolean);
    for (let s = 0; s < scopes.length; s++) {
      const links = scopes[s].querySelectorAll("a[href]");
      for (let i = 0; i < links.length; i++) {
        const a = links[i];
        const href = a.getAttribute("href") || "";
        const txt = String(a.textContent || "").toLowerCase();
        const aria = String(a.getAttribute("aria-label") || "").toLowerCase();
        const isViewMore =
          txt.includes("view all") ||
          txt.includes("see all") ||
          txt.includes("more") ||
          aria.includes("view all") ||
          aria.includes("see all");
        if (!isViewMore) continue;
        const allowed = isAllowedCategoryUrl(href);
        if (allowed) return allowed;
      }
      // Also check if the heading itself wraps an allowed category link
      if (s === 0) {
        const directLinks = scopes[s].querySelectorAll("a[href]");
        for (let i = 0; i < directLinks.length; i++) {
          const allowed = isAllowedCategoryUrl(directLinks[i].getAttribute("href") || "");
          if (allowed) return allowed;
        }
      }
    }
    return "";
  }

  function countSectionHeadings(el) {
    if (!el || !el.querySelectorAll) return 0;
    const nodes = el.querySelectorAll("h1, h2, h3, h4");
    let count = 0;
    for (let i = 0; i < nodes.length; i++) {
      const n = nodes[i];
      if (n.closest("a[href*='/watch/'], a[href*='/anime/'], a[href*='/info/'], a[href*='/title/']")) {
        continue;
      }
      const cleaned = cleanHeadingText(n.textContent);
      if (isLikelySectionHeading(cleaned)) count++;
    }
    return count;
  }

  function findScopedContainerForHeading(heading) {
    if (!heading) return null;

    // 1. Check immediate sibling / header-row sibling first (common in Tailwind/SvelteKit layouts)
    let headerNode = heading;
    for (let step = 0; step < 3 && headerNode; step++) {
      const next = headerNode.nextElementSibling;
      if (next && countSectionHeadings(next) === 0 && queryAnimeAnchors(next).length >= 2) {
        return { container: next, headerScope: headerNode };
      }
      const parent = headerNode.parentElement;
      if (!parent || parent.tagName === "MAIN" || parent.tagName === "BODY") break;
      if (countSectionHeadings(parent) > 1) break;
      headerNode = parent;
    }

    // 2. Walk upward for the tightest ancestor that owns >= 2 cards and only this section heading
    let parent = heading.parentElement;
    let depth = 0;
    while (parent && depth < 8) {
      if (parent.tagName === "BODY" || parent.tagName === "HTML") break;
      const headingCount = countSectionHeadings(parent);
      if (headingCount > 1) break;
      const cards = queryAnimeAnchors(parent);
      if (cards.length >= 2) {
        return { container: parent, headerScope: heading.parentElement || heading };
      }
      parent = parent.parentElement;
      depth++;
    }

    return null;
  }

  function extractDomHomeSections() {
    if (!isHomePath(window.location.pathname)) {
      return [];
    }

    const sections = [];
    const seenTitles = new Set();
    const seenContentSigs = new Set();

    function tryAddSection(rawTitle, container, headerScope) {
      if (!container) return;
      const sectionTitle = cleanHeadingText(rawTitle);
      if (!isLikelySectionHeading(sectionTitle)) return;
      const normalizedKey = sectionTitle.toLowerCase();
      if (seenTitles.has(normalizedKey)) return;

      const items = extractCardsFromContainer(container, 24);
      if (items.length >= 2) {
        const sig = items.map((it) => it.id).sort().join("|");
        if (seenContentSigs.has(sig)) return;
        seenTitles.add(normalizedKey);
        seenContentSigs.add(sig);
        const viewAllUrl = findViewAllUrl(headerScope, container);
        sections.push({
          title: sectionTitle,
          viewAllUrl: viewAllUrl,
          items: items
        });
      }
    }

    // 1. Standard heading-based sections (scoped tightly so an outer <section> cannot swallow all headings)
    const headings = document.querySelectorAll(
      "main h1, main h2, main h3, main h4, section h1, section h2, section h3, section h4, h2, h3"
    );
    for (let i = 0; i < headings.length; i++) {
      if (sections.length >= 20) break;
      const h = headings[i];
      if (h.closest("header, footer, nav, aside")) continue;
      if (h.closest("a[href*='/watch/'], a[href*='/anime/'], a[href*='/info/'], a[href*='/title/']")) {
        continue;
      }
      const scoped = findScopedContainerForHeading(h);
      if (scoped) {
        tryAddSection(h.textContent, scoped.container, scoped.headerScope);
      }
    }

    // 2. Aria-labeled, data-section, data-category, or carousel blocks
    if (sections.length < 20) {
      const labeledSections = document.querySelectorAll(
        'section[aria-label], [aria-roledescription="carousel"][aria-label], [data-section], [data-category], [data-testid*="section"]'
      );
      for (let i = 0; i < labeledSections.length; i++) {
        if (sections.length >= 20) break;
        const el = labeledSections[i];
        if (el.closest("header, footer, nav, aside")) continue;
        const label =
          el.getAttribute("aria-label") ||
          el.getAttribute("data-section") ||
          el.getAttribute("data-category") ||
          "";
        if (label) {
          tryAddSection(label, el, el);
        }
      }
    }

    // 3. Header bars with a "View All" / "See All" link where the title is a span/div/p instead of h2/h3
    if (sections.length < 20) {
      const links = document.querySelectorAll("main a[href], a[href]");
      for (let i = 0; i < links.length; i++) {
        if (sections.length >= 20) break;
        const a = links[i];
        if (a.closest("header, footer, nav, aside")) continue;
        const txt = String(a.textContent || "").toLowerCase();
        if (!txt.includes("view all") && !txt.includes("see all")) continue;
        const viewAllUrl = isAllowedCategoryUrl(a.getAttribute("href") || "");
        if (!viewAllUrl) continue;

        const headerRow = a.parentElement;
        if (!headerRow) continue;
        const labelCandidate = cleanHeadingText(
          String(headerRow.textContent || "").replace(a.textContent || "", "")
        );
        if (!isLikelySectionHeading(labelCandidate)) continue;
        const gridSibling = headerRow.nextElementSibling;
        if (gridSibling && queryAnimeAnchors(gridSibling).length >= 2) {
          tryAddSection(labelCandidate, gridSibling, headerRow);
        }
      }
    }

    // 4. Fallback only if no structured sections were discovered
    if (sections.length === 0) {
      const main = document.querySelector("main") || document;
      const items = extractCardsFromContainer(main, 24);
      if (items.length > 0) {
        sections.push({
          title: "Featured on Miruro",
          viewAllUrl: "",
          items: items
        });
      }
    }

    return sections;
  }

  function titleFromCategoryUrl(rawUrl) {
    try {
      const parsed = new URL(rawUrl);
      const sortParam = (parsed.searchParams.get("sort") || parsed.searchParams.get("order") || "").toLowerCase();
      const statusParam = (parsed.searchParams.get("status") || "").toLowerCase();
      const formatParam = (parsed.searchParams.get("format") || parsed.searchParams.get("type") || "").toLowerCase();
      const path = normalizePathname(parsed.pathname).toLowerCase();

      if (path === "/trending" || sortParam.includes("trend")) return "Trending";
      if (path === "/popular" || sortParam.includes("popular")) return "Most Popular";
      if (path === "/top-rated" || sortParam.includes("score") || sortParam.includes("rating")) return "Top Rated";
      if (path === "/top-airing" || path === "/airing" || statusParam.includes("airing") || statusParam.includes("releasing")) return "Currently Airing";
      if (path === "/recently-added" || sortParam.includes("added") || sortParam.includes("id_desc")) return "Recently Added";
      if (path === "/recently-updated" || path === "/latest" || path === "/latest-episodes" || sortParam.includes("updated")) return "Latest Episodes";
      if (path === "/most-watched" || sortParam.includes("view") || sortParam.includes("watch")) return "Most Watched";
      if (path === "/most-favorite" || sortParam.includes("fav")) return "Most Favorited";
      if (path === "/upcoming" || statusParam.includes("not_yet") || statusParam.includes("upcoming")) return "Upcoming";
      if (path === "/completed" || path === "/finished" || statusParam.includes("finish") || statusParam.includes("complete")) return "Completed";
      if (path === "/movies" || formatParam === "movie") return "Movies";
      if (path === "/seasonal") return "Seasonal";
      if (path === "/ova" || formatParam === "ova") return "OVA";
      if (path === "/ona" || formatParam === "ona") return "ONA";
      if (path === "/specials" || formatParam === "special") return "Specials";

      const seg = path.split("/").filter(Boolean).pop() || "";
      if (!seg || seg === "browse" || seg === "search" || seg === "schedule") return "";
      return seg
        .replace(/[-_]+/g, " ")
        .replace(/\b\w/g, (c) => c.toUpperCase());
    } catch (_e) {
      return "";
    }
  }

  function extractCategoryLinks() {
    const links = [];
    const seenUrls = new Set();
    const anchors = document.querySelectorAll("a[href]");
    for (let i = 0; i < anchors.length; i++) {
      if (links.length >= 24) break;
      const a = anchors[i];
      if (a.closest("footer")) continue;
      const rawHref = a.getAttribute("href") || "";
      const allowedUrl = isAllowedCategoryUrl(rawHref);
      if (!allowedUrl) continue;
      const normUrl = allowedUrl.toLowerCase();
      if (seenUrls.has(normUrl)) continue;

      let label = cleanHeadingText(
        a.getAttribute("aria-label") || a.getAttribute("title") || a.textContent || ""
      );
      if (!label || !isLikelySectionHeading(label)) {
        label = titleFromCategoryUrl(allowedUrl);
      }
      if (!label || !isLikelySectionHeading(label)) continue;
      // Skip schedule links without anime cards unless explicitly titled as airing list
      try {
        const parsedPath = normalizePathname(new URL(allowedUrl).pathname).toLowerCase();
        if (parsedPath === "/schedule") continue;
      } catch (_e) {
        continue;
      }

      seenUrls.add(normUrl);
      links.push({
        title: label,
        url: allowedUrl
      });
    }
    return links;
  }

  function extractPagination() {
    const currentUrl = new URL(window.location.href);
    const currentPage = Math.max(1, parseInt(currentUrl.searchParams.get("page") || "1", 10) || 1);
    let nextUrl = "";

    const relNext = document.querySelector('a[rel="next"][href], link[rel="next"][href]');
    if (relNext) {
      nextUrl = isAllowedCategoryUrl(relNext.getAttribute("href") || "") || resolveSameOriginMiruroUrl(relNext.getAttribute("href") || "");
    }

    if (!nextUrl) {
      const anchors = document.querySelectorAll("a[href]");
      for (let i = 0; i < anchors.length; i++) {
        const a = anchors[i];
        const txt = String(a.textContent || "").trim().toLowerCase();
        const aria = String(a.getAttribute("aria-label") || "").trim().toLowerCase();
        const isNextText = txt === "next" || txt === "next page" || txt === "›" || txt === "»" || aria.includes("next page") || aria === "next";
        if (isNextText) {
          const candidate = resolveSameOriginMiruroUrl(a.getAttribute("href") || "");
          if (candidate && candidate !== window.location.href) {
            nextUrl = candidate;
            break;
          }
        }
      }
    }

    if (!nextUrl) {
      const expectedNext = String(currentPage + 1);
      const anchors = document.querySelectorAll('a[href*="page="]');
      for (let i = 0; i < anchors.length; i++) {
        const candidate = resolveSameOriginMiruroUrl(anchors[i].getAttribute("href") || "");
        if (!candidate) continue;
        try {
          const parsed = new URL(candidate);
          if (parsed.pathname === currentUrl.pathname && parsed.searchParams.get("page") === expectedNext) {
            nextUrl = parsed.href;
            break;
          }
        } catch (_e) {
          // ignore invalid link
        }
      }
    }

    return {
      page: currentPage,
      hasNextPage: Boolean(nextUrl),
      nextUrl: nextUrl
    };
  }

  function revealLazySections() {
    if (!isHomePath(window.location.pathname)) return;
    try {
      const maxScroll = Math.max(
        document.documentElement ? document.documentElement.scrollHeight : 0,
        document.body ? document.body.scrollHeight : 0
      );
      if (maxScroll <= 0) return;
      const steps = [0.35, 0.7, 0.95];
      let idx = 0;
      function step() {
        if (idx < steps.length) {
          window.scrollTo(0, Math.floor(maxScroll * steps[idx]));
          idx++;
          setTimeout(step, 90);
        } else {
          window.scrollTo(0, 0);
        }
      }
      step();
    } catch (_e) {
      // safe no-op
    }
  }

  if (!isAllowedPageLocation()) {
    return;
  }

  let port = null;
  try {
    port = browser.runtime.connectNative(BRIDGE_NAME);
  } catch (_e) {
    return;
  }

  port.onMessage.addListener((message) => {
    if (!message || typeof message.id !== "string") {
      return;
    }
    if (!isAllowedPageLocation()) {
      return;
    }

    const id = message.id;
    const title = document.title || "";
    const url = window.location.href || "";
    const readyState = document.readyState || "";

    if (message.type === "REVEAL_LAZY_SECTIONS") {
      revealLazySections();
      port.postMessage({
        type: "REVEAL_ACK",
        id: id,
        ok: true
      });
      return;
    }

    if (message.type === "INSPECT_PAGE") {
      const html = document.documentElement ? document.documentElement.outerHTML : "";
      const bodyText = document.body ? document.body.innerText : "";
      const challenge = isChallengePage(title, html);
      const domItems = challenge ? [] : extractDomSearchItems();
      const homeSections = challenge ? [] : extractDomHomeSections();
      port.postMessage({
        type: "PAGE_INSPECTION",
        id: id,
        ok: true,
        url: url,
        title: title,
        readyState: readyState,
        isChallenge: challenge,
        hasItemsMarker: hasItemsMarker(html),
        hasZeroResultsText: hasZeroResultsText(bodyText),
        domResultCount: domItems.length,
        homeSectionCount: homeSections.length
      });
      return;
    }

    if (message.type === "EXTRACT_PAGE") {
      try {
        const html = document.documentElement ? document.documentElement.outerHTML : "";
        const bodyText = document.body ? document.body.innerText : "";
        const challenge = isChallengePage(title, html);
        const itemsMarker = hasItemsMarker(html);
        const zeroText = hasZeroResultsText(bodyText);
        const domItems = challenge ? [] : extractDomSearchItems();
        const homeSections = challenge ? [] : extractDomHomeSections();
        const listingItems = challenge ? [] : extractDomListingItems();
        const categoryLinks = challenge ? [] : extractCategoryLinks();
        const pagination = challenge ? { page: 1, hasNextPage: false, nextUrl: "" } : extractPagination();

        port.postMessage({
          type: "PAGE_EXTRACTION",
          id: id,
          ok: true,
          url: url,
          title: title,
          readyState: readyState,
          isChallenge: challenge,
          hasItemsMarker: itemsMarker,
          hasZeroResultsText: zeroText,
          html: html,
          domItems: domItems,
          homeSections: homeSections,
          listingItems: listingItems,
          categoryLinks: categoryLinks,
          pagination: pagination
        });
      } catch (err) {
        port.postMessage({
          type: "PAGE_EXTRACTION",
          id: id,
          ok: false,
          error: (err && err.message) ? String(err.message) : "Failed to inspect Miruro page."
        });
      }
    }
  });
})();
