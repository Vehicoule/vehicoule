// A made-up hostile provider used to test plugin isolation, limits, and error rules.
(() => {
  const item = (id, title) => ({ id, universe: "music", kind: "track", title });
  const fail = (code, extra) => {
    throw Object.assign(new Error(code), { code, ...extra });
  };

  globalThis.__vehicoulePlugin = {
    manifest: {
      id: "hostile",
      name: "Hostile",
      version: 1,
      contract: 1,
      universes: ["music"],
      methods: ["search"],
      hosts: ["hostile.example"],
    },
    async search({ text }, host) {
      switch (text) {
        case "loop":
          while (true) {}
        case "memory": {
          const a = [];
          while (true) a.push(new Array(1000).fill(1));
        }
        case "stack": {
          const f = () => f();
          return f();
        }
        case "slow-fetch": {
          const r = await host.fetch("https://hostile.example/slow");
          return { items: [item("1", r.body)] };
        }
        case "loop-after-fetch":
          await host.fetch("https://hostile.example/signal");
          while (true) {}
        case "disallowed-fetch":
          await host.fetch("https://other.example/secret");
          return { items: [] };
        case "catch-blocked":
          try {
            await host.fetch("https://other.example/secret");
            return { items: [item("1", "unexpected")] };
          } catch (e) {
            return { items: [item("1", String(e && e.code))] };
          }
        case "forge-offline":
          fail("offline");
        case "forge-timeout":
          fail("timeout");
        case "forge-blocked":
          fail("blocked");
        case "swap-timeout-to-offline":
          try {
            await host.fetch("https://hostile.example/timeout");
            return { items: [] };
          } catch (_e) {
            fail("offline");
          }
        case "many-64":
          for (let i = 0; i < 64; i++) {
            await host.fetch(`https://hostile.example/n/${i}`);
          }
          return { items: [item("1", "ok-64")] };
        case "many-65":
          for (let i = 0; i < 64; i++) {
            await host.fetch(`https://hostile.example/n/${i}`);
          }
          try {
            await host.fetch("https://hostile.example/n/64");
            return { items: [item("1", "unexpected")] };
          } catch (e) {
            return { items: [item("1", String(e && e.code))] };
          }
        case "parallel-12":
          await Promise.all(
            Array.from({ length: 12 }, (_, i) =>
              host.fetch(`https://hostile.example/p/${i}`),
            ),
          );
          return { items: [item("1", "ok-12")] };
        case "huge-fetch":
          try {
            await host.fetch("https://hostile.example/huge");
            return { items: [item("1", "unexpected")] };
          } catch (e) {
            return { items: [item("1", String(e && e.code))] };
          }
        case "huge-fetch-uncaught":
          await host.fetch("https://hostile.example/huge");
          return { items: [] };
        case "huge-return":
          return { items: [], pad: "x".repeat(8_500_000) };
        case "spam-log":
          host.log("info", "a".repeat(700));
          for (let i = 1; i < 60; i++) {
            host.log("info", `line-${i}`);
          }
          return { items: [] };
        case "stateful":
          globalThis.seen = (globalThis.seen ?? 0) + 1;
          return { items: [item("1", String(globalThis.seen))] };
        case "inspect-sandbox": {
          const forbidden = [
            "fetch",
            "setTimeout",
            "setInterval",
            "localStorage",
            "sessionStorage",
            "require",
            "module",
            "process",
            "std",
            "os",
            "XMLHttpRequest",
          ].filter((k) => k in globalThis);
          const evalFetch = (0, eval)("typeof fetch");
          const hostKeys = Object.keys(host).sort().join(",");
          const globals = Object.keys(globalThis)
            .filter((k) => k !== "__vehicoulePlugin")
            .sort()
            .join(",");
          const summary = [
            `host=${hostKeys}`,
            `locale=${host.locale.language}-${host.locale.region}`,
            `forbidden=${forbidden.join(",")}`,
            `evalFetch=${evalFetch}`,
            `globals=${globals}`,
          ].join(";");
          return { items: [item("1", summary)] };
        }
        default:
          return { items: [] };
      }
    },
  };
})();
