// node --test tools/test_landing.mjs
import assert from "node:assert/strict"
import { readFileSync } from "node:fs"
import test from "node:test"
import { runInNewContext } from "node:vm"

const html = readFileSync(new URL("../server/lambda/landing.html", import.meta.url), "utf8")
const script = html.match(/<script>([\s\S]+?)<\/script>/)[1]

// Exercita o JavaScript servido pela página sem enviar formulários ou consultar o servidor.
function openLanding(search, loggedIn = false) {
  const elements = {}
  const handlers = {}
  const playLinks = []
  for (const [tag, id] of html.matchAll(/<[^<>]+\bid="([^"]+)"[^<>]*>/g)) {
    const element = {
      value: tag.match(/value="([^"]+?)"/)?.[1],
      href: tag.match(/href="([^"]+?)"/)?.[1].replaceAll("&amp;", "&"),
      addEventListener(event, fn) { this[event] = fn },
      classList: { add() {}, remove() {} }
    }
    elements[id] = element
    if (tag.includes("data-play")) playLinks.push(element)
  }
  const document = {
    documentElement: { setAttribute() {} },
    querySelector() {},
    querySelectorAll: selector => selector === "a[data-play]" ? playLinks : [],
    getElementById: id => elements[id],
    addEventListener(event, fn) { handlers[event] = fn }
  }
  const localStorage = { setItem() {}, getItem: key => loggedIn && key === "lg_web_s" ? "ok" : null }
  runInNewContext(script, { document, window: {}, location: { search }, URL, URLSearchParams, localStorage, setTimeout() {} })
  return { elements, handlers }
}

test("Botões preservam a campanha sem converter utm_content em código de indicação", () => {
  for (const loggedIn of [false, true]) {
    const { elements } = openLanding("?utm_source=youtube&utm_medium=social&utm_campaign=teste_1&utm_content=ABC123&email=privado", loggedIn)
    for (const btn of [elements.heroMainCta, elements.mobCtaBtn]) {
      const dest = new URL(btn.href)
      assert.equal(dest.origin, "https://play.google.com")
      assert.equal(dest.searchParams.get("id"), "com.ligeirinho.filtrocorridas")
      assert.equal(dest.searchParams.get("referrer"), "utm_source=youtube&utm_medium=social&utm_campaign=teste_1")
    }
    assert.equal(elements.navPrimary.href, loggedIn ? "/conta" : elements.heroMainCta.href)
  }
})

test("Simulador soma busca, viagem e dois minutos de espera e reage às metas", () => {
  const { elements: el, handlers } = openLanding("?utm_source=nome%40exemplo.org")
  assert.ok(!el.heroMainCta.href.includes("exemplo"))
  assert.equal(el.simMetrics.textContent, "R$ 26,40/h · R$ 1,25/km · bruto")
  assert.equal(el.simVerdict.className, "verdict-card no")
  el.slRph.value = "25"
  el.slRpk.value = "1.2"
  el.slEmb.value = "2.4"
  el.slEmb.input()
  assert.equal(el.simVerdict.className, "verdict-card ok")
  handlers.click({target: { closest: () => ({dataset: {veh: "carro"}}) }})
  assert.equal(el.simApp.textContent, "UberX")
  assert.equal(el.simVerdict.className, "verdict-card ok")
})
