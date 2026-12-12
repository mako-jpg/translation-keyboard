/**
 * 韓国語ヘルパー 単語解説API（Cloudflare Workers AI 無料枠で動作）
 *
 * POST /translate  … 訳文だけを速く返す
 *   Body:   { "text": "日本語の文", "politeness": "haeyo" | "hamnida" | "banmal" | "business" | "cute" | "custom", "toneText": "（custom のとき）自分の言い方" }
 *   200:    { korean }
 * POST /explain    … 単語解説
 *   Body:   { "text": "日本語の文", "politeness": ..., "korean": "（任意）この訳を解説する" }
 *   200:    { korean, grammar, words: [{ ko, reading, meaning, pos, base, note }] }
 * POST /check      … 自分で書いた韓国語の添削
 *   Body:   { "text": "韓国語の文" }
 *   200:    { corrected, japanese, notes: [{ wrong, right, reason }] }
 *   どれも Header: Authorization: Bearer <APP_TOKEN>
 *   429:    { error: "quota" }  … 1日の無料枠（10,000 Neurons）を使い切った
 *
 * GET /usage       … 今日のAI使用量 { used, limit, freeLimit, resetAt }（ニューロン）
 *   1日の上限（DAILY_LIMIT、初期値 9,000）に達したら、AIの呼び出しを止めて 429 を返す。
 *   無料枠（10,000）より手前で止めるので、有料プランにしても課金されない。
 *
 * GET /app/latest  … アプリの最新バージョン（GitHubの「latest」リリース）
 *   200: { versionCode, title, size, publishedAt }
 * GET /app/apk     … 最新APKをそのまま返す
 *   どちらも Authorization: Bearer <APP_TOKEN> が必要。
 *   非公開リポジトリを読むため、Secret「GITHUB_TOKEN」（読み取り専用）を使う。
 */

import { DurableObject } from "cloudflare:workers";

export interface Env {
  AI: Ai;
  APP_TOKEN: string;
  MODEL?: string;
  GITHUB_TOKEN?: string;
  GITHUB_REPO?: string;
  DAILY_LIMIT?: string;
  USAGE: DurableObjectNamespace<UsageCounter>;
}

// ───────────── 使用量カウンター ─────────────

const FREE_NEURONS = 10_000;
const DEFAULT_DAILY_LIMIT = 9_000;

/** 今日（UTC基準。日本時間の朝9時に切り替わる）の使用ニューロンを数える */
export class UsageCounter extends DurableObject {
  async get(day: string): Promise<number> {
    const s = await this.ctx.storage.get<{ day: string; used: number }>("state");
    return s && s.day === day ? s.used : 0;
  }

  async add(day: string, neurons: number): Promise<number> {
    const used = (await this.get(day)) + neurons;
    await this.ctx.storage.put("state", { day, used });
    return used;
  }
}

function today(): string {
  return new Date().toISOString().slice(0, 10);
}

function nextReset(): string {
  const d = new Date();
  d.setUTCHours(24, 0, 0, 0);
  return d.toISOString();
}

function dailyLimit(env: Env): number {
  const n = Number(env.DAILY_LIMIT);
  return Number.isFinite(n) && n > 0 ? Math.min(n, FREE_NEURONS) : DEFAULT_DAILY_LIMIT;
}

function counter(env: Env) {
  return env.USAGE.get(env.USAGE.idFromName("global"));
}

// モデルごとの単価（100万トークンあたりのニューロン）。わからないモデルは高めに見積もる
const RATES: Record<string, [number, number]> = {
  "@cf/google/gemma-4-26b-a4b-it": [9_091, 27_273],
  "@cf/meta/llama-3.3-70b-instruct-fp8-fast": [26_668, 204_805],
  "@cf/qwen/qwen3-30b-a3b-fp8": [4_625, 30_475],
};
const FALLBACK_RATE: [number, number] = [26_668, 204_805];

function estimateNeurons(model: string, out: unknown, messages: ChatMessage[], raw: string): number {
  const u = ((out ?? {}) as Record<string, any>).usage ?? {};
  // トークン数が返ってこないときは、文字数で多めに見積もる（日本語・韓国語は1文字≒1トークン強）
  const inTok = Number(u.prompt_tokens ?? u.input_tokens) ||
    messages.reduce((n, m) => n + m.content.length, 0) * 1.2;
  const outTok = Number(u.completion_tokens ?? u.output_tokens) || raw.length * 1.5;
  const [ri, ro] = RATES[model] ?? FALLBACK_RATE;
  return (inTok * ri + outTok * ro) / 1_000_000;
}

type Politeness = "haeyo" | "hamnida" | "banmal" | "business" | "cute";

// 上から順に試す（Gemma 4 → Llama 3.3 70B → Qwen3）
const DEFAULT_MODELS =
  "@cf/google/gemma-4-26b-a4b-it,@cf/meta/llama-3.3-70b-instruct-fp8-fast,@cf/qwen/qwen3-30b-a3b-fp8";
const MAX_INPUT_CHARS = 500;
const MAX_WORDS = 30;

const POLITENESS_RULE: Record<Politeness, string> = {
  haeyo: "해요체（〜요で終わる、やわらかい丁寧語）",
  hamnida: "합니다체（〜ㅂ니다/습니다で終わる、かしこまった丁寧語）",
  banmal: "반말（友達同士のタメ口）",
  business: "上司や取引先に送るビジネス向けの丁寧な言い方（합니다체中心、ていねいで簡潔）",
  cute: "かわいく親しみのある言い方（해요체ベースで、やわらかい語尾や애교のある表現）",
};

/** 言い方の指示を作る。custom のときは利用者が書いた言い方（短く切る）を使う */
function toneRule(politeness: unknown, toneText: unknown): string {
  if (politeness === "custom") {
    const t = String(toneText ?? "").replace(/\s+/g, " ").trim().slice(0, 80);
    if (t) return `利用者が指定した次の言い方：「${t}」`;
  }
  const key = (["haeyo", "hamnida", "banmal", "business", "cute"] as const).find((k) => k === politeness) ?? "haeyo";
  return POLITENESS_RULE[key];
}

interface Word {
  ko: string;
  reading: string;
  meaning: string;
  pos: string;
  base: string;
  note: string;
}

interface Explanation {
  korean: string;
  grammar: string;
  words: Word[];
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);

    if (request.method === "GET" && url.pathname === "/") {
      return json({ ok: true, service: "ko-helper-api" });
    }

    const isApp = request.method === "GET" && (url.pathname === "/app/latest" || url.pathname === "/app/apk");
    const isAi = request.method === "POST" &&
      (url.pathname === "/explain" || url.pathname === "/translate" || url.pathname === "/check");
    const isUsage = request.method === "GET" && url.pathname === "/usage";
    if (!isApp && !isAi && !isUsage) {
      return json({ error: "not_found" }, 404);
    }

    // 合言葉チェック（他人に無料枠やAPKを使われないように）
    if (!env.APP_TOKEN || request.headers.get("Authorization") !== `Bearer ${env.APP_TOKEN}`) {
      return json({ error: "unauthorized" }, 401);
    }

    if (url.pathname === "/usage") {
      const used = await counter(env).get(today());
      return json({
        used: Math.round(used * 10) / 10,
        limit: dailyLimit(env),
        freeLimit: FREE_NEURONS,
        resetAt: nextReset(),
      });
    }
    if (url.pathname === "/app/latest") return appLatest(env);
    if (url.pathname === "/app/apk") return appApk(env);

    let body: { text?: unknown; politeness?: unknown; toneText?: unknown; korean?: unknown };
    try {
      body = await request.json();
    } catch {
      return json({ error: "bad_json" }, 400);
    }

    const text = String(body.text ?? "").trim().slice(0, MAX_INPUT_CHARS);
    if (!text) return json({ error: "empty" }, 400);

    const rule = toneRule(body.politeness, body.toneText);

    if (url.pathname === "/check") {
      return runModels(env, checkMessages(text), 1600, (raw) => {
        const parsed = extractJson(raw) as Record<string, unknown> | null;
        if (!parsed) return null;
        const corrected = str(parsed.corrected);
        if (!/[\uAC00-\uD7A3]/.test(corrected)) return null;
        const notes = Array.isArray(parsed.notes) ? parsed.notes : [];
        return {
          corrected,
          japanese: str(parsed.japanese),
          notes: notes.slice(0, 12).map((n) => {
            const x = (n ?? {}) as Record<string, unknown>;
            return { wrong: str(x.wrong), right: str(x.right), reason: str(x.reason) };
          }).filter((n) => n.right || n.reason),
        };
      });
    }

    if (url.pathname === "/translate") {
      return runModels(env, translateMessages(text, rule), 1024, (raw) => {
        const korean = cleanTranslation(raw);
        return korean ? { korean } : null;
      });
    }

    // /explain：訳が渡されたら、その訳を分解するだけ（速い）。なければ訳から作る
    const given = String(body.korean ?? "").trim().slice(0, MAX_INPUT_CHARS);
    if (given) {
      return runModels(env, breakdownMessages(text, given), 2400, (raw) => {
        const parsed = extractJson(raw);
        if (!parsed) return null;
        const r = normalize({ ...(parsed as object), korean: given });
        return r.words.length ? r : null;
      });
    }
    return runModels(env, buildMessages(text, rule), 2800, (raw) => {
      const parsed = extractJson(raw);
      if (!parsed) return null;
      const r = normalize(parsed);
      return r.korean ? r : null;
    });
  },
} satisfies ExportedHandler<Env>;

type ChatMessage = { role: string; content: string };

/** モデルごとの入力。考える（reasoning）モードがあるモデルは切って、返事を速く・安くする */
function buildInput(model: string, messages: ChatMessage[], maxTokens = 1200) {
  const input: Record<string, unknown> = { messages, max_tokens: maxTokens, temperature: 0.2 };
  if (/gemma-4|qwen3/i.test(model)) {
    input.chat_template_kwargs = { enable_thinking: false };
  }
  return input;
}

/** モデルの返事からテキストを取り出す（従来の response 形式と OpenAI 形式の両方に対応） */
function extractText(out: unknown): string {
  const o = (out ?? {}) as Record<string, any>;
  let text: unknown = o.response;
  if (text == null && Array.isArray(o.choices)) text = o.choices[0]?.message?.content ?? o.choices[0]?.text;
  if (text == null && o.result) text = o.result.response;
  if (typeof text !== "string") text = text == null ? "" : JSON.stringify(text);
  // 考えた過程（<think>…</think>）が混ざっていたら取り除く
  return (text as string).replace(/<think>[\s\S]*?<\/think>/gi, "");
}

/**
 * MODEL に書いたモデルを先頭から試す。返事を pick に通して、使える結果ならそれを返す。
 * 使えないモデル・読めない返事なら次のモデルへ。
 */
async function runModels(
  env: Env,
  messages: ChatMessage[],
  maxTokens: number,
  pick: (raw: string) => unknown | null,
): Promise<Response> {
  // 今日の上限に達していたら、AIを呼ばずに止める（課金されないように）
  const day = today();
  const stub = counter(env);
  const limit = dailyLimit(env);
  if ((await stub.get(day)) >= limit) {
    return json({ error: "quota", limit, resetAt: nextReset() }, 429);
  }

  const models = (env.MODEL || DEFAULT_MODELS).split(",").map((m) => m.trim()).filter(Boolean);
  for (const model of models) {
    try {
      const out = await (env.AI as unknown as { run: (m: string, i: unknown) => Promise<unknown> }).run(
        model,
        buildInput(model, messages, maxTokens),
      );
      const raw = extractText(out);
      // 使った分を記録（返事が使えなくても消費はしている）
      await stub.add(day, estimateNeurons(model, out, messages, raw));
      const result = pick(raw);
      if (result) return json(result);
      console.warn("unusable_output", model);
    } catch (e) {
      const message = e instanceof Error ? e.message : String(e);
      // Cloudflare側の無料枠切れ（例: "4006: you have used up your daily free allocation of 10,000 neurons"）
      if (/4006|free allocation|neurons/i.test(message)) {
        await stub.add(day, limit); // 今日はもう呼ばない
        return json({ error: "quota", limit, resetAt: nextReset() }, 429);
      }
      console.error("AI error", model, message);
    }
  }
  return json({ error: "ai_failed" }, 502);
}

/** 訳文だけを作る（短い出力なので速い） */
function translateMessages(text: string, rule: string): ChatMessage[] {
  const system = [
    "あなたはプロの日韓翻訳者です。",
    `ユーザーの日本語を、韓国人が実際に使う自然な韓国語に翻訳してください。言い方は必ず ${rule} にします。`,
    "関西弁や話し言葉も、意味とニュアンスを汲んで自然に訳してください。",
    "出力は翻訳した韓国語の文だけ。説明・引用符・ローマ字・日本語は付けないでください。",
  ].join("\n");
  return [
    { role: "system", content: system },
    { role: "user", content: text },
  ];
}

/** 訳文の余計な部分（引用符・前置き）を落とす */
function cleanTranslation(raw: string): string {
  let t = raw.trim();
  t = t.replace(/^```[a-z]*\s*|```$/gi, "").trim();
  t = t.replace(/^(韓国語|번역|Korean)\s*[:：]\s*/i, "");
  t = t.replace(/^["「『“]+|["」』”]+$/g, "").trim();
  // ハングルが入っていなければ失敗扱い
  return /[\uAC00-\uD7A3]/.test(t) ? t : "";
}

/** 韓国語を勉強中の日本人が書いた韓国語を添削する */
function checkMessages(text: string): ChatMessage[] {
  const system = [
    "あなたは日本人に韓国語を教える先生です。",
    "ユーザーが自分で書いた韓国語を、意味を変えずに正しい綴り・分かち書き（띄어쓰기）・文法に直してください。",
    "不自然な言い回しも、自然な形に直してかまいません。間違いがなければそのまま返します。",
    "出力は次の形のJSONだけ。説明文やコードブロックは付けないでください。",
    '{"corrected": "直した韓国語", "japanese": "直した文の日本語の意味", "notes": [{"wrong": "まちがっていた部分", "right": "直した形", "reason": "なぜ直したか（日本語で短く）"}]}',
    "間違いがないときは notes を空の配列にします。",
  ].join("\n");
  return [
    { role: "system", content: system },
    { role: "user", content: text },
  ];
}

/** 渡された韓国語訳を単語に分けて解説する（訳を作り直さないぶん速い） */
function breakdownMessages(text: string, korean: string): ChatMessage[] {
  const system = [
    "あなたは日本人に韓国語を教える先生です。",
    "日本語の元の文と、その韓国語訳が渡されます。韓国語訳を単語（助詞・語尾も意味のある単位で）に分けて、日本語で短く解説してください。",
    "出力は次の形のJSONだけ。説明文やコードブロックは付けないでください。",
    '{"grammar": "文のポイント（日本語で1文）", "words": [{"ko": "文中の形", "reading": "カタカナの読み", "meaning": "日本語の意味", "pos": "品詞", "base": "原形（同じなら空文字）", "note": "短いメモ（なければ空文字）"}]}',
    "words は韓国語訳の出現順に並べてください。",
  ].join("\n");
  return [
    { role: "system", content: system },
    { role: "user", content: `日本語：${text}\n韓国語訳：${korean}` },
  ];
}

function buildMessages(text: string, rule: string): ChatMessage[] {
  const system = [
    "あなたは日本人に韓国語を教える先生です。",
    `ユーザーの日本語を自然な韓国語に翻訳してください。言い方は必ず ${rule} にします。`,
    "そのうえで、翻訳した韓国語を単語（助詞・語尾も意味のある単位で）に分けて、日本語で解説します。",
    "出力は次の形のJSONだけにしてください。説明文やコードブロックは付けないでください。",
    "{",
    '  "korean": "翻訳した韓国語の文",',
    '  "grammar": "文全体の文法や言い回しのポイント（日本語で1〜2文）",',
    '  "words": [',
    '    {"ko": "韓国語の単語（文中の形）", "reading": "カタカナの読み", "meaning": "日本語の意味",',
    '     "pos": "品詞（名詞・動詞・形容詞・助詞・語尾など）", "base": "辞書に載っている原形（同じなら空文字）",',
    '     "note": "活用・使い方の短いメモ（なければ空文字）"}',
    "  ]",
    "}",
    "words は文中の出現順に並べてください。",
  ].join("\n");

  return [
    { role: "system", content: system },
    { role: "user", content: text },
  ];
}

/** モデルの出力からJSON部分を取り出す（```json で囲まれていても対応） */
function extractJson(raw: string): unknown | null {
  const cleaned = raw.replace(/```(?:json)?/gi, "").trim();
  const start = cleaned.indexOf("{");
  const end = cleaned.lastIndexOf("}");
  if (start < 0 || end <= start) return null;
  try {
    return JSON.parse(cleaned.slice(start, end + 1));
  } catch {
    return null;
  }
}

function str(v: unknown): string {
  return typeof v === "string" ? v.trim() : v == null ? "" : String(v).trim();
}

function normalize(input: unknown): Explanation {
  const o = (input ?? {}) as Record<string, unknown>;
  const words = Array.isArray(o.words) ? o.words : [];
  return {
    korean: str(o.korean),
    grammar: str(o.grammar),
    words: words.slice(0, MAX_WORDS).map((w) => {
      const x = (w ?? {}) as Record<string, unknown>;
      return {
        ko: str(x.ko),
        reading: str(x.reading),
        meaning: str(x.meaning),
        pos: str(x.pos),
        base: str(x.base),
        note: str(x.note),
      };
    }).filter((w) => w.ko),
  };
}

// ───────────── アプリの更新配信 ─────────────

const APK_NAME = "ko-helper.apk";

interface Release {
  name?: string;
  published_at?: string;
  assets?: { id: number; name: string; size: number }[];
}

function githubHeaders(env: Env, accept = "application/vnd.github+json"): Record<string, string> {
  return {
    Accept: accept,
    Authorization: `Bearer ${env.GITHUB_TOKEN}`,
    "User-Agent": "ko-helper-api",
    "X-GitHub-Api-Version": "2022-11-28",
  };
}

async function fetchLatestRelease(env: Env): Promise<Release | Response> {
  if (!env.GITHUB_TOKEN) return json({ error: "no_github_token" }, 503);
  const repo = env.GITHUB_REPO || "mako-jpg/translation-keyboard";
  const res = await fetch(`https://api.github.com/repos/${repo}/releases/tags/latest`, {
    headers: githubHeaders(env),
  });
  if (res.status === 401 || res.status === 403) return json({ error: "github_auth" }, 502);
  if (res.status === 404) return json({ error: "no_release" }, 404);
  if (!res.ok) return json({ error: "github_failed", status: res.status }, 502);
  return (await res.json()) as Release;
}

async function appLatest(env: Env): Promise<Response> {
  const rel = await fetchLatestRelease(env);
  if (rel instanceof Response) return rel;
  const asset = rel.assets?.find((a) => a.name === APK_NAME);
  // リリース名は「最新版 (#12)」の形。#のあとの数字がアプリの versionCode
  const m = /#(\d+)/.exec(rel.name ?? "");
  if (!asset || !m) return json({ error: "no_apk" }, 404);
  return json({
    versionCode: Number(m[1]),
    title: rel.name,
    size: asset.size,
    publishedAt: rel.published_at,
  });
}

async function appApk(env: Env): Promise<Response> {
  const rel = await fetchLatestRelease(env);
  if (rel instanceof Response) return rel;
  const asset = rel.assets?.find((a) => a.name === APK_NAME);
  if (!asset) return json({ error: "no_apk" }, 404);
  const repo = env.GITHUB_REPO || "mako-jpg/translation-keyboard";

  // GitHubはファイル本体の場所へリダイレクトする。トークンを渡さないように、リダイレクト先は自分で取りに行く
  const first = await fetch(`https://api.github.com/repos/${repo}/releases/assets/${asset.id}`, {
    headers: githubHeaders(env, "application/octet-stream"),
    redirect: "manual",
  });
  let file: Response = first;
  const location = first.headers.get("Location");
  if (first.status >= 300 && first.status < 400 && location) {
    file = await fetch(location);
  }
  if (!file.ok || !file.body) return json({ error: "download_failed", status: file.status }, 502);

  return new Response(file.body, {
    headers: {
      "Content-Type": "application/vnd.android.package-archive",
      "Content-Length": String(asset.size),
      "Content-Disposition": `attachment; filename="${APK_NAME}"`,
      "Cache-Control": "no-store",
    },
  });
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8" },
  });
}
