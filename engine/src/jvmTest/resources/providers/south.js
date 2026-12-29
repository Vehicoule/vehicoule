// A made-up provider that can do little: music only, no pages, no codes, its own spelling and durations.
(() => {
  const track = (id, title, creator, seconds) => ({
    id, universe: "music", kind: "track", title, creators: [{ name: creator }], durationMs: seconds * 1000,
  });
  const tracks = [
    track("77", "Lumiere", "Ana Ferreira", 202), // the same one, written without its accent
    track("78", "Harbour Lights (Remastered)", "Ana Ferreira", 189), // the same one, said another way
    track("79", "Harbour Lights - Karaoke Version", "Sing It Yourself", 188), // not the same
    track("80", "帰り道", "藤井 春", 176),
    track("81", "Only in the South", "Someone Else", 150),
  ];
  const plain = (text) => text.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase();

  globalThis.__vehicoulePlugin = {
    manifest: {
      id: "south", name: "South", version: 1, contract: 1, universes: ["music"],
      methods: ["search", "radio", "open"], hosts: ["south.example"],
    },
    async search({ text }) {
      const words = plain(text).split(/\s+/).filter(Boolean);
      return { items: tracks.filter((item) => words.some((word) => plain(`${item.title} ${item.creators[0].name}`).includes(word))) };
    },
    async radio({ id }) {
      return { items: tracks.filter((item) => item.id !== id).reverse() };
    },
    async open({ id }) {
      if (!tracks.some((item) => item.id === id)) throw Object.assign(new Error("gone"), { code: "not_found" });
      return { files: [{ url: `https://south.example/${id}.mp3`, mime: "audio/mpeg", role: "media" }] };
    },
  };
})();
