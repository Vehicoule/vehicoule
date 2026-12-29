// A made-up provider that can do everything, in the three universes, and knows public codes.
(() => {
  const by = (name) => [{ name, id: `person:${name}` }];
  const track = (n, title, seconds, extra) => ({
    id: `t${n}`, universe: "music", kind: "track", title, creators: by("Ana Ferreira"), durationMs: seconds * 1000,
    codes: { isrc: `ZZNOR260000${n}` }, parent: { id: "a1", title: "Low Tide" }, number: n, ...extra,
  });
  const tracks = [
    track(1, "Lumière", 201),
    track(2, "Harbour Lights", 188),
    track(3, "Harbour Lights (Live)", 243),
    track(4, "帰り道", 176, { creators: by("藤井 春") }),
    track(5, "Only in the North", 150),
  ];
  const album = { id: "a1", universe: "music", kind: "album", title: "Low Tide", creators: by("Ana Ferreira"), year: 2014, count: 5 };
  const others = [
    { id: "f1", universe: "video", kind: "film", title: "The Lighthouse Keeper's Son", year: 1998, durationMs: 6420000, codes: { imdb: "tt00000001" } },
    { id: "s1", universe: "video", kind: "series", title: "Dix minutes d'arrêt", year: 2021, count: 1 },
    { id: "b1", universe: "books", kind: "book", title: "Notes from a Smaller Sea", creators: by("Olof Lind"), codes: { isbn: "9780000000002" } },
    { id: "m1", universe: "books", kind: "book", section: "manga", title: "雨の図書館", count: 12 },
  ];
  const all = [...tracks, album, ...others];
  const plain = (text) => text.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase();
  const fail = (code, extra) => { throw Object.assign(new Error(code), { code, ...extra }); };
  const find = (id) => all.find((item) => item.id === id) ?? fail("not_found");
  const pageSize = 2;
  const paged = (items, next) => {
    const from = Number(next ?? 0);
    return { items: items.slice(from, from + pageSize), next: from + pageSize < items.length ? String(from + pageSize) : undefined };
  };

  globalThis.__vehicoulePlugin = {
    manifest: {
      id: "north", name: "North", version: 1, contract: 1, universes: ["music", "video", "books"],
      methods: ["search", "browse", "details", "radio", "open", "lyrics"], hosts: ["north.example", "*.north.example"],
    },
    async search({ text, kinds, next }) {
      const words = plain(text).split(/\s+/).filter(Boolean);
      const found = all.filter((item) => (!kinds || kinds.includes(item.kind))
        && words.every((word) => plain([item.title, ...(item.creators ?? []).map((c) => c.name)].join(" ")).includes(word)));
      return paged(found, next);
    },
    async browse({ at, universe }) {
      const items = all.filter((item) => item.universe === universe);
      return typeof at === "object"
        ? { title: "Everything", rows: [{ title: "Everything", items }] }
        : { rows: [{ title: "New in the North", items: items.slice(0, 3), more: "everything" }], categories: [{ id: "calm", title: "Calm" }] };
    },
    async details({ id, next }) {
      const item = find(id);
      return { item: next ? undefined : item, description: "Made up.", content: id === "a1" ? paged(tracks, next) : undefined };
    },
    async radio({ id }) {
      return { items: tracks.filter((item) => item.id !== id) };
    },
    async open({ id }, host) {
      find(id);
      const { status, body } = await host.fetch(`https://api.north.example/open/${id}`);
      if (status === 404) fail("not_found");
      if (status === 429) fail("rate_limited", { retryAfterMs: 1000 });
      if (status !== 200) fail("unavailable");
      return JSON.parse(body);
    },
    async lyrics({ title }) {
      return [{ title, creators: ["Ana Ferreira"], durationMs: 201000, synced: "[00:01.00]Première ligne\n[00:05.00]Deuxième ligne" }];
    },
  };
})();
