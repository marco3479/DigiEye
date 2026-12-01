export function providerError(status, code) {
  if (status === 402 || ["credit_balance_exhausted", "insufficient_quota", "billing_hard_limit_reached"].includes(code)) {
    return {code: "quota_exhausted", message: "DigiEye's API project has no available quota. Check API billing and limits."};
  }
  if (status === 429) return {code: "rate_limited", message: "The voice service is busy. Try again shortly."};
  return {code: "provider_error", message: "OpenAI could not complete this request."};
}
