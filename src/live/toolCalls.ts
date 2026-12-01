export type Call = { type: "function_call"; name: string; arguments: string; call_id: string };
type Envelope = { type: string; delegation_id?: string; event?: { type: string; item?: Call; response?: { status?: string; output?: Call[] } } };

// A voice session may have overlapping delegations. A response can finish with
// several tool calls. Return all their outputs before asking it to continue.
export class ToolCalls {
  private pending = new Map<string, Map<string, Call>>();
  private seen = new Set<string>();
  discardPending() { this.pending.clear(); }
  collect(envelope: Envelope): Call[] {
    const event = envelope.event;
    if (envelope.type !== "response.event" || !event) return [];
    const id = envelope.delegation_id ?? "direct-response";
    const group = this.pending.get(id) ?? new Map<string, Call>();
    const add = (item?: Call) => {
      if (item?.type === "function_call" && item.call_id && !this.seen.has(item.call_id)) group.set(item.call_id, item);
    };
    if (event.type === "response.output_item.done") {
      add(event.item);
      if (group.size) this.pending.set(id, group);
      return [];
    }
    if (["response.failed", "response.incomplete", "response.cancelled"].includes(event.type)) {
      this.pending.delete(id);
      return [];
    }
    if (event.type !== "response.completed" && event.type !== "response.done") return [];
    this.pending.delete(id);
    if (event.response?.status && event.response.status !== "completed") return [];
    event.response?.output?.forEach(add);
    const calls = [...group.values()].filter(call => !this.seen.has(call.call_id));
    for (const call of calls) this.seen.add(call.call_id);
    return calls;
  }
}
