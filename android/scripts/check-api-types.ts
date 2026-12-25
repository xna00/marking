#!/usr/bin/env node
/// <reference types="node" />

// 从 Android 的 Kotlin 契约文件翻译生成 TS 类型，并生成与服务端 Api 类型的
// 双向可赋值检查。生成结果不手写修改，由 npm run typecheck 重新生成并校验。

import fs from "node:fs";
import path from "node:path";

const androidDir = path.resolve(import.meta.dirname, "..");
const sourcePath = path.join(
  androidDir,
  "app/src/main/java/top/xna00/marking/ApiContracts.kt",
);
const outputPath = path.join(androidDir, "build/generated/api-contracts.ts");

type TokenKind = "ident" | "string" | "number" | "symbol";

interface Token {
  kind: TokenKind;
  value: string;
  line: number;
}

interface Annotation {
  name: string;
  args: Token[][];
}

interface TypeRef {
  name: string;
  args: TypeRef[];
  nullable: boolean;
  line: number;
}

interface FieldDecl {
  name: string;
  wireName: string;
  type: TypeRef;
  defaulted: boolean;
  annotations: Annotation[];
  line: number;
}

interface ClassDecl {
  name: string;
  tsName: string;
  fields: FieldDecl[];
  nested: ClassDecl[];
  line: number;
}

interface EndpointDecl {
  path: string;
  request: TypeRef;
  response: TypeRef;
  line: number;
}

interface ParsedSource {
  classes: ClassDecl[];
  endpoints: EndpointDecl[];
}

const NO_REQUEST_TYPES = new Set(["NoRequest", "Unit"]);

function tokenize(source: string): Token[] {
  const tokens: Token[] = [];
  let i = 0;
  let line = 1;
  const isIdentStart = (c: string): boolean => /[A-Za-z_]/.test(c);
  const isIdentPart = (c: string): boolean => /[A-Za-z0-9_]/.test(c);

  while (i < source.length) {
    const ch = source[i];
    if (ch === "\n") {
      line++;
      i++;
      continue;
    }
    if (/\s/.test(ch)) {
      i++;
      continue;
    }
    if (ch === "/" && source[i + 1] === "/") {
      while (i < source.length && source[i] !== "\n") i++;
      continue;
    }
    if (ch === "/" && source[i + 1] === "*") {
      i += 2;
      while (i < source.length && !(source[i] === "*" && source[i + 1] === "/")) {
        if (source[i] === "\n") line++;
        i++;
      }
      i += 2;
      continue;
    }
    if (ch === '"') {
      const startLine = line;
      i++;
      let value = "";
      while (i < source.length && source[i] !== '"') {
        if (source[i] === "\\") {
          const next = source[i + 1] ?? "";
          value += next === "n" ? "\n" : next === "t" ? "\t" : next === "r" ? "\r" : next;
          i += 2;
        } else {
          if (source[i] === "\n") line++;
          value += source[i];
          i++;
        }
      }
      if (source[i] !== '"') throw new Error(`unterminated string at line ${startLine}`);
      i++;
      tokens.push({ kind: "string", value, line: startLine });
      continue;
    }
    if (isIdentStart(ch)) {
      const start = i;
      const startLine = line;
      i++;
      while (i < source.length && isIdentPart(source[i])) i++;
      tokens.push({ kind: "ident", value: source.slice(start, i), line: startLine });
      continue;
    }
    if (/[0-9]/.test(ch)) {
      const start = i;
      const startLine = line;
      i++;
      while (i < source.length && /[0-9.]/.test(source[i])) i++;
      tokens.push({ kind: "number", value: source.slice(start, i), line: startLine });
      continue;
    }
    tokens.push({ kind: "symbol", value: ch, line });
    i++;
  }
  return tokens;
}

class KotlinContractParser {
  private readonly tokens: Token[];
  private index = 0;

  constructor(tokens: Token[]) {
    this.tokens = tokens;
  }

  parseAll(): ParsedSource {
    const classes: ClassDecl[] = [];
    const endpoints: EndpointDecl[] = [];
    while (this.index < this.tokens.length) {
      const token = this.tokens[this.index];
      const next = this.tokens[this.index + 1];
      const prev = this.tokens[this.index - 1];
      if (token?.kind === "ident" && token.value === "data" && next?.value === "class") {
        classes.push(this.parseDataClass(""));
      } else if (
        token?.kind === "ident" &&
        token.value === "ApiEndpoint" &&
        prev?.value !== "class" &&
        next?.value === "<"
      ) {
        endpoints.push(this.parseEndpoint());
      } else {
        this.index++;
      }
    }
    return { classes, endpoints };
  }

  private parseEndpoint(): EndpointDecl {
    const endpointToken = this.expect("ApiEndpoint");
    this.expect("<");
    const types: TypeRef[] = [this.parseType()];
    while (this.peek()?.value === ",") {
      this.advance();
      types.push(this.parseType());
    }
    this.expect(">");
    if (types.length !== 2) {
      throw new Error(`line ${endpointToken.line}: ApiEndpoint requires 2 type arguments`);
    }
    this.expect("(");
    const pathToken = this.advance();
    if (pathToken.kind !== "string") {
      throw new Error(`line ${pathToken.line}: ApiEndpoint path must be a string literal`);
    }
    this.expect(")");
    return {
      path: pathToken.value,
      request: types[0] ?? { name: "NoRequest", args: [], nullable: false, line: endpointToken.line },
      response: types[1] ?? { name: "Unit", args: [], nullable: false, line: endpointToken.line },
      line: endpointToken.line,
    };
  }

  private peek(offset = 0): Token | undefined {
    return this.tokens[this.index + offset];
  }

  private advance(): Token {
    const token = this.tokens[this.index];
    if (!token) throw new Error("unexpected end of Kotlin source");
    this.index++;
    return token;
  }

  private expect(value: string): Token {
    const token = this.advance();
    if (token.value !== value) {
      throw new Error(`line ${token.line}: expected '${value}', got '${token.value}'`);
    }
    return token;
  }

  private expectIdent(): Token {
    const token = this.advance();
    if (token.kind !== "ident") {
      throw new Error(`line ${token.line}: expected identifier, got '${token.value}'`);
    }
    return token;
  }

  private parseAnnotation(): Annotation {
    this.expect("@");
    let name = this.expectIdent().value;
    while (this.peek()?.value === ".") {
      this.advance();
      name += `.${this.expectIdent().value}`;
    }
    const args: Token[][] = [];
    if (this.peek()?.value === "(") {
      this.advance();
      let depth = 1;
      let current: Token[] = [];
      while (this.index < this.tokens.length && depth > 0) {
        const token = this.advance();
        if (token.value === "(") {
          depth++;
          if (depth > 1) current.push(token);
        } else if (token.value === ")") {
          depth--;
          if (depth === 0) {
            if (current.length > 0 || args.length > 0) args.push(current);
          } else {
            current.push(token);
          }
        } else if (token.value === "," && depth === 1) {
          args.push(current);
          current = [];
        } else {
          current.push(token);
        }
      }
      if (depth !== 0) throw new Error(`line ${this.peek()?.line ?? 0}: unterminated annotation`);
    }
    return { name, args };
  }

  private parseDataClass(parentTsName: string): ClassDecl {
    const dataToken = this.expect("data");
    this.expect("class");
    const nameToken = this.expectIdent();
    const tsName = parentTsName ? `${parentTsName}_${nameToken.value}` : nameToken.value;
    this.expect("(");
    const fields: FieldDecl[] = [];

    while (this.peek()?.value !== ")") {
      if (!this.peek()) {
        throw new Error(`line ${dataToken.line}: unterminated constructor for ${nameToken.value}`);
      }
      const annotations: Annotation[] = [];
      while (this.peek()?.value === "@") annotations.push(this.parseAnnotation());
      while (
        this.peek()?.kind === "ident" &&
        ["private", "protected", "public", "internal", "override"].includes(this.peek()?.value ?? "")
      ) {
        this.advance();
      }
      const valToken = this.advance();
      if (valToken.value !== "val" && valToken.value !== "var") {
        throw new Error(`line ${valToken.line}: expected val/var, got '${valToken.value}'`);
      }
      const fieldName = this.expectIdent();
      this.expect(":");
      const type = this.parseType();
      let defaulted = false;
      if (this.peek()?.value === "=") {
        defaulted = true;
        this.advance();
        this.skipDefaultValue();
      }
      fields.push({
        name: fieldName.value,
        wireName: this.findAnnotationString(annotations, "SerialName") ?? fieldName.value,
        type,
        defaulted,
        annotations,
        line: fieldName.line,
      });
      if (this.peek()?.value === ",") {
        this.advance();
      } else if (this.peek()?.value !== ")") {
        const token = this.peek();
        throw new Error(
          `line ${token?.line ?? fieldName.line}: expected ',' or ')', got '${token?.value ?? "EOF"}'`,
        );
      }
    }
    this.expect(")");

    const nested: ClassDecl[] = [];
    if (this.peek()?.value === "{") {
      this.advance();
      const bodyStart = this.index;
      let depth = 1;
      while (this.index < this.tokens.length && depth > 0) {
        const token = this.advance();
        if (token.value === "{") depth++;
        else if (token.value === "}") depth--;
      }
      if (depth !== 0) throw new Error(`line ${dataToken.line}: unterminated class body`);
      const bodyEnd = this.index - 1;
      const save = this.index;
      this.index = bodyStart;
      while (this.index < bodyEnd) {
        const token = this.peek();
        const next = this.peek(1);
        if (token?.kind === "ident" && token.value === "data" && next?.value === "class") {
          nested.push(this.parseDataClass(tsName));
        } else {
          this.index++;
        }
      }
      this.index = save;
    }

    return { name: nameToken.value, tsName, fields, nested, line: dataToken.line };
  }

  private parseType(): TypeRef {
    const start = this.expectIdent();
    let name = start.value;
    while (this.peek()?.value === ".") {
      this.advance();
      name += `.${this.expectIdent().value}`;
    }
    const args: TypeRef[] = [];
    if (this.peek()?.value === "<") {
      this.advance();
      while (this.peek()?.value !== ">") {
        args.push(this.parseType());
        if (this.peek()?.value === ",") {
          this.advance();
        } else if (this.peek()?.value !== ">") {
          const token = this.peek();
          throw new Error(
            `line ${token?.line ?? start.line}: expected ',' or '>', got '${token?.value ?? "EOF"}'`,
          );
        }
      }
      this.expect(">");
    }
    let nullable = false;
    if (this.peek()?.value === "?") {
      nullable = true;
      this.advance();
    }
    return { name, args, nullable, line: start.line };
  }

  private skipDefaultValue(): void {
    let depth = 0;
    while (this.index < this.tokens.length) {
      const token = this.peek();
      if (!token) return;
      if (depth === 0 && (token.value === "," || token.value === ")")) return;
      if (["(", "[", "{", "<"].includes(token.value)) depth++;
      else if ([")", "]", "}", ">"].includes(token.value)) depth--;
      this.advance();
    }
  }

  private findAnnotationString(annotations: Annotation[], name: string): string | undefined {
    const annotation = annotations.find((item) => item.name.split(".").pop() === name);
    if (!annotation) return undefined;
    const arg = annotation.args[0]?.[0];
    if (!arg || arg.kind !== "string") {
      throw new Error(`annotation @${name} requires a string argument`);
    }
    return arg.value;
  }
}

function flattenClasses(classes: ClassDecl[]): ClassDecl[] {
  const all: ClassDecl[] = [];
  for (const cls of classes) {
    all.push(cls, ...flattenClasses(cls.nested));
  }
  return all;
}

function annotationTokens(field: FieldDecl, name: string): Token[] | undefined {
  return field.annotations.find((item) => item.name.split(".").pop() === name)?.args[0];
}

function stringUnionValues(field: FieldDecl): string[] | undefined {
  const annotation = field.annotations.find((item) => item.name.split(".").pop() === "TsStringUnion");
  if (!annotation) return undefined;
  const values: string[] = [];
  for (const arg of annotation.args) {
    const token = arg[0];
    if (!token || token.kind !== "string") {
      throw new Error(`line ${field.line}: @TsStringUnion requires string arguments`);
    }
    values.push(token.value);
  }
  if (values.length === 0) throw new Error(`line ${field.line}: @TsStringUnion needs values`);
  return values;
}

function tupleSize(field: FieldDecl): number | undefined {
  const tokens = annotationTokens(field, "TsTuple");
  if (!tokens) return undefined;
  const token = tokens[0];
  if (!token || token.kind !== "number") {
    throw new Error(`line ${field.line}: @TsTuple requires a number argument`);
  }
  const size = Number(token.value);
  if (!Number.isInteger(size) || size <= 0) {
    throw new Error(`line ${field.line}: @TsTuple size must be a positive integer`);
  }
  return size;
}

function typeBaseName(type: TypeRef): string {
  const parts = type.name.split(".");
  return parts[parts.length - 1] ?? type.name;
}

function resolveClassRef(
  type: TypeRef,
  context: ClassDecl | undefined,
  byName: Map<string, ClassDecl>,
  byTsName: Map<string, ClassDecl>,
): string {
  const raw = type.name;
  if (byTsName.has(raw)) return raw;
  if (raw.includes(".")) {
    const parts = raw.split(".");
    let current: ClassDecl | undefined = byName.get(parts[0] ?? "");
    for (let i = 1; i < parts.length && current; i++) {
      current = current.nested.find((child) => child.name === parts[i]);
    }
    if (current) return current.tsName;
  }
  const local = context?.nested.find((child) => child.name === raw);
  if (local) return local.tsName;
  const topLevel = byName.get(raw);
  if (topLevel) return topLevel.tsName;
  throw new Error(`line ${type.line}: unknown Kotlin type '${raw}'`);
}

function renderCoreType(
  type: TypeRef,
  context: ClassDecl | undefined,
  byName: Map<string, ClassDecl>,
  byTsName: Map<string, ClassDecl>,
): string {
  const base = typeBaseName(type);
  if (["String"].includes(base)) return "string";
  if (["Int", "Long", "Short", "Byte", "Float", "Double"].includes(base)) return "number";
  if (base === "Boolean") return "boolean";
  if (base === "Unit") return "void";
  if (["List", "MutableList", "Array"].includes(base)) {
    const element = type.args[0];
    if (!element) throw new Error(`line ${type.line}: ${base} requires a type argument`);
    const rendered = renderTypeRef(element, context, byName, byTsName);
    return /[|&]/.test(rendered) ? `(${rendered})[]` : `${rendered}[]`;
  }
  if (["Map", "MutableMap"].includes(base)) {
    const key = type.args[0];
    const value = type.args[1];
    if (!key || !value || typeBaseName(key) !== "String") {
      throw new Error(`line ${type.line}: only Map<String, T> is supported`);
    }
    return `Record<string, ${renderTypeRef(value, context, byName, byTsName)}>`;
  }
  return resolveClassRef(type, context, byName, byTsName);
}

function renderTypeRef(
  type: TypeRef,
  context: ClassDecl | undefined,
  byName: Map<string, ClassDecl>,
  byTsName: Map<string, ClassDecl>,
): string {
  const base = renderCoreType(
    type.nullable ? { ...type, nullable: false } : type,
    context,
    byName,
    byTsName,
  );
  return type.nullable ? `${base} | null` : base;
}

function renderFieldType(
  field: FieldDecl,
  context: ClassDecl,
  byName: Map<string, ClassDecl>,
  byTsName: Map<string, ClassDecl>,
): { type: string; optional: boolean } {
  const optional = field.type.nullable && field.defaulted;
  const union = stringUnionValues(field);
  const tuple = tupleSize(field);
  let core: string;

  if (union) {
    core = union.map((value) => JSON.stringify(value)).join(" | ");
  } else if (tuple !== undefined) {
    const base = typeBaseName(field.type);
    if (!["List", "MutableList", "Array"].includes(base)) {
      throw new Error(`line ${field.line}: @TsTuple can only be used on List<T>`);
    }
    const element = field.type.args[0];
    if (!element) throw new Error(`line ${field.line}: @TsTuple needs List<T>`);
    const renderedElement = renderTypeRef(element, context, byName, byTsName);
    core = `[${Array.from({ length: tuple }, () => renderedElement).join(", ")}]`;
  } else {
    core = renderCoreType(
      field.type.nullable ? { ...field.type, nullable: false } : field.type,
      context,
      byName,
      byTsName,
    );
  }

  const type = !optional && field.type.nullable ? `${core} | null` : core;
  return { type, optional };
}

function propertyKey(name: string): string {
  return /^[A-Za-z_$][A-Za-z0-9_$]*$/.test(name) ? name : JSON.stringify(name);
}

function renderInterface(cls: ClassDecl, byName: Map<string, ClassDecl>, byTsName: Map<string, ClassDecl>): string {
  const lines = [`export interface ${cls.tsName} {`];
  for (const field of cls.fields) {
    const rendered = renderFieldType(field, cls, byName, byTsName);
    lines.push(
      `  ${propertyKey(field.wireName)}${rendered.optional ? "?" : ""}: ${rendered.type};`,
    );
  }
  lines.push("}");
  return lines.join("\n");
}

function endpointPathSegments(pathname: string, line: number): string[] {
  const trimmed = pathname.replace(/^\/+|\/+$/g, "");
  const parts = trimmed.split("/").filter((part) => part.length > 0);
  if (parts[0] !== "api" || parts.length < 2) {
    throw new Error(`line ${line}: API path must start with /api/ and have at least one segment`);
  }
  return parts.slice(1);
}

function apiPathExpression(segments: readonly string[]): string {
  return segments.map((segment) => `[${JSON.stringify(segment)}]`).join("");
}

function checkName(segments: readonly string[]): string {
  return segments.map((segment) => segment.replace(/[^A-Za-z0-9_]/g, "_")).join("_");
}

function main(): void {
  const source = fs.readFileSync(sourcePath, "utf8");
  const parser = new KotlinContractParser(tokenize(source));
  const { classes, endpoints } = parser.parseAll();
  if (classes.length === 0) throw new Error(`no data class found in ${sourcePath}`);
  if (endpoints.length === 0) throw new Error(`no ApiEndpoint declaration found in ${sourcePath}`);
  const all = flattenClasses(classes);
  const byName = new Map<string, ClassDecl>();
  const byTsName = new Map<string, ClassDecl>();
  for (const cls of all) {
    if (byName.has(cls.name)) throw new Error(`duplicate Kotlin class ${cls.name}`);
    if (byTsName.has(cls.tsName)) throw new Error(`duplicate generated TS name ${cls.tsName}`);
    byName.set(cls.name, cls);
    byTsName.set(cls.tsName, cls);
  }

  const renderedEndpoints = endpoints.map((endpoint) => {
    const segments = endpointPathSegments(endpoint.path, endpoint.line);
    const requestBase = typeBaseName(endpoint.request);
    const request =
      NO_REQUEST_TYPES.has(requestBase) && endpoint.request.args.length === 0
        ? undefined
        : renderTypeRef(endpoint.request, undefined, byName, byTsName);
    const response = renderTypeRef(endpoint.response, undefined, byName, byTsName);
    return { endpoint, segments, request, response };
  });

  const parts: string[] = [];
  parts.push("// 由 android/scripts/check-api-types.ts 从 ApiContracts.kt 自动生成，请勿手改。");
  parts.push('import type { Api } from "@marking/server";');
  parts.push("");
  for (const cls of all) {
    parts.push(renderInterface(cls, byName, byTsName));
    parts.push("");
  }
  parts.push("type Expect<T extends true> = T;");
  parts.push("type MutuallyAssignable<A, B> = [A] extends [B] ? ([B] extends [A] ? true : false) : false;");
  parts.push("type ArgsOf<F> = F extends (...args: infer P) => unknown ? P : never;");
  parts.push("type AwaitedReturn<F> = F extends (...args: never[]) => infer R ? Awaited<R> : never;");
  parts.push("");
  for (const { segments, request, response } of renderedEndpoints) {
    const endpoint = `Api${apiPathExpression(segments)}`;
    const name = checkName(segments);
    const argsAssertion = request ? `[${request}]` : "[]";
    parts.push(`type _check_${name}_request = Expect<MutuallyAssignable<ArgsOf<${endpoint}>, ${argsAssertion}>>;`);
    parts.push(
      `type _check_${name}_response = Expect<MutuallyAssignable<AwaitedReturn<${endpoint}>, ${response}>>;`,
    );
    parts.push("");
  }
  parts.push("export {};");
  parts.push("");

  fs.mkdirSync(path.dirname(outputPath), { recursive: true });
  const content = parts.join("\n");
  const previous = fs.existsSync(outputPath) ? fs.readFileSync(outputPath, "utf8") : "";
  if (previous !== content) fs.writeFileSync(outputPath, content, "utf8");
  console.log(
    `[api-contract] generated ${path.relative(androidDir, outputPath)} (${all.length} types, ${renderedEndpoints.length} endpoints)`,
  );
}

main();
