# AI usage and billing

Open **Wealth → Overview → AI usage & billing**. Pick Claude, Gemini or ChatGPT and select a month. Use **Edit monthly figures** to record a plan, currency, payment, next bill and usage. Save each month separately. A blank value means unknown. Enter zero for a free plan.

Kafra keeps prompt counts, input and output tokens, API cost and subscription payments separate. Each month uses one billing currency per provider. The MYR estimate uses the saved exchange rate. Today shows upcoming AI bills within seven days of a recorded renewal date. No charge is made or forecast into your ledger.

## Chat activity

Extract your account export on your device, then tap **Chat JSON**. Kafra reads the file locally and saves only monthly counts. Time zones are normalized to Malaysia time. Review the affected months before saving. A new import replaces counts for those months, so use a complete export covering the months you select.

| Provider | File | Counted activity |
| --- | --- | --- |
| ChatGPT | `conversations.json` from the data export | Dated user messages in the conversation mapping, including branches, excluding hidden messages |
| Claude | `conversations.json` from the data export | Dated messages sent by the human |
| Gemini | Google Takeout → My Activity → Gemini Apps → `MyActivity.json` | Dated English entries beginning with “Prompted” |

These counts depend on what was retained in your exports. They do not measure your remaining plan quota or infer token costs. For a different export layout, use manual entry.

## API usage and charges

Tap **API CSV** and choose a UTF-8 file. Use separate files for each provider. The following example shows one day's usage per row.

```csv
date,input_tokens,output_tokens,cost,currency
2026-01-03,3000,500,0.024,USD
2026-01-04,9200,1200,0.080,USD
```

Include the month or date and at least one of the three numeric columns. Currency defaults to USD. Costs are standard currency units. Input and output counts are whole numbers. Save a full month of data together. Repeated imports replace those monthly values. Kafra preserves the subscription amount.

Kafra searches existing expense descriptions for the provider’s name and common merchant descriptors. Review possible matches before using a charge as the subscription figure. Purchases through an app store may require manual entry. The spending chart counts only bank transactions, so tracking an invoice here adds no duplicate charge.

Kafra has no live connection to consumer AI accounts and needs no API keys for this feature. Keep raw chat exports outside the repository and delete unneeded copies.
