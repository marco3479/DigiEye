// Keep archive content out of diagnostics. Paging coordinates are sufficient to
// distinguish a repeated search from progress through a long conversation.
export function historyPaging(args: Record<string,unknown>) {
  const mode = args.mode;
  const cursor = args.cursor ?? 0, offset = args.offset ?? 0;
  return {
    mode: mode === "latest" || mode === "search" || mode === "read" ? mode : "invalid",
    cursor: Number.isSafeInteger(cursor) ? cursor : null,
    offset: Number.isSafeInteger(offset) ? offset : null,
  };
}

export class HistoryLookup {
  private pages = new Map<string,string>();
  private epoch = 0;
  reset() { this.epoch++; this.pages.clear(); }

  async read(args:Record<string,unknown>, read:()=>Promise<string>, trace:(info:Record<string,unknown>)=>void) {
    const paging = historyPaging(args);
    const {mode,cursor,offset} = paging;
    const key = JSON.stringify([mode,mode==="read" ? args.id : null,
      mode==="search" && typeof args.query==="string" ? args.query.trim().toLowerCase() : null,cursor,offset]);
    const previous = this.pages.get(key);
    if (previous) {
      trace({...paging,outcome:"repeated page"});
      return previous;
    }
    const epoch = this.epoch;
    const result = await read();
    let page;
    try { page=JSON.parse(result); } catch { trace({...paging,outcome:"non-JSON receipt"}); return result; }
    const supported = page && (mode==="search" ? Array.isArray(page.matches) :
      (mode==="latest" || mode==="read") && (page.found===false ||
        (typeof page.id==="string" && Array.isArray(mode==="latest" ? page.recent : page.lines))));
    if (!supported || page.error) { trace({...paging,outcome:"unexpected receipt"}); return result; }
    const next = Number.isSafeInteger(page.next) ? page.next : null;
    const nextOffset = Number.isSafeInteger(page.nextOffset) ? page.nextOffset : 0;
    trace({...paging,outcome:"returned",matches:Array.isArray(page.matches)?page.matches.length:undefined,
      lines:Array.isArray(page.lines)?page.lines.length:undefined,found:page.found===false?false:undefined,next,nextOffset});
    if (epoch===this.epoch) {
      if (this.pages.size>=32) this.pages.delete(this.pages.keys().next().value!);
      this.pages.set(key,JSON.stringify({alreadyReturned:true,next,nextOffset,
        guidance:"This exact history page was already returned. Use its evidence and the caller’s current instructions to take the next direct step. If essential information is still missing, use a different page or ask one focused question."}));
    }
    return result;
  }
}
