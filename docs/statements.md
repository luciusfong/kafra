# Import a statement

Open **Wealth → Accounts**, choose the institution and tap **Import statement**. Use **Choose statement** to select a file. To search email, [connect Gmail](../GOOGLE.md) first, enter up to 12 trusted addresses or exact domains separated by commas, then tap **Find statements**. Verify the sender before opening an attachment.

The importer reads transactions and an optional account balance. Institution layouts vary. The examples below use fictional transactions. For fund units, NAV or individual holdings, use the manual account form or a [broker connection](../BROKERS.md).

## CSV

Use UTF-8 with a header on the first nonblank line. Commas, semicolons and tabs are supported. Quote fields containing the delimiter. Start with the signed amount layout for spending and income.

```csv
Date,Description,Amount,Currency,Balance,Category,Transfer
2026-03-01,Salary,3200.00,MYR,3500.00,Salary,no
2026-03-02,"Cafe, Central",-12.50,MYR,3487.50,Food,no
2026-03-03,TNG top up,-50.00,MYR,3437.50,,yes
```

Alternatively, use separate debit and credit columns. Fill only one with a nonzero amount per row. Leave the other blank or enter zero or a dash. A signed Amount column takes precedence if present.

```csv
Posting Date,Details,Debit,Credit
01/03/2026,Salary,,3200.00
02/03/2026,Cafe,12.50,
```

Headers ignore case, spaces and punctuation. Use one name from each required row and either Amount or both Debit and Credit.

| Field | Recognized headers |
| --- | --- |
| Date, required | Date, Transaction Date, Posting Date, Value Date, Date Time, Created On |
| Description, required | Description, Transaction Description, Details, Merchant, Narrative, Payee, Reference |
| Amount | Amount, Transaction Amount, Signed Amount, Amount MYR, Amount RM |
| Debit | Debit, Debit Amount, Withdrawal, Withdrawals, Money Out |
| Credit | Credit, Credit Amount, Deposit, Deposits, Money In |
| Currency, optional | Currency, Currency Code, CCY |
| Balance, optional | Closing Balance, Running Balance, Balance |
| Category, optional | Category |
| Transfer, optional | Transfer, Is Transfer |

- Use a four-digit year. Accepted examples include `2026-03-02`, `02/03/2026`, `02-03-2026`, `02.03.2026`, `2 Mar 2026` and `2-Mar-2026`. A date such as `01/02/2026` means 1 February.
- Use a decimal point. Expenses are negative. `-12.50`, `12.50 DR`, `12.50-` and `(12.50)` represent the same debit. Credits may use `12.50` or `12.50 CR`. Blank currency cells inherit the account currency.
- Use `yes`, `true` or `1` for transfers and `no`, `false` or `0` for income or expenses. Leave blank for automatic classification. Kafra suggests a category from the description when a category is absent or unrecognized.

## Text PDFs

Choose a PDF with selectable text. Enter its password on the phone if prompted. Kafra does not save the password. Scanned pages, screenshots and PDFs that prohibit text extraction require a CSV or manual entry.

The reader looks for a date, description and amount with two decimal places on one line. Use an explicit sign or debit/credit marker. A second trailing amount may be a running balance and requires review. The reader skips opening balances and can recognize closing labels such as **Closing balance**, **Ending balance**, **Baki akhir**, **Baki penutup** and **Net asset value**.

```text
Statement date: 31/03/2026
01/03/2026 Opening balance 300.00
01/03/2026 Salary 3200.00 CR
02/03/2026 Cafe RM 12.50 DR
03/03/2026 TNG top up 50.00-
Closing balance: MYR 3437.50
```

## Review and save

1. Choose the existing account or name a new one. Verify the three-letter currency. Reuse the same account for overlapping statements.
2. Compare each page of the preview with the source. **Edit** flagged rows to confirm amounts, dates and categories. Use **Add missing transaction** if a PDF split a line. Unresolved warnings exclude a row from saving.
3. Previously imported rows are locked. Possible duplicates start unchecked. Select genuine repeats, such as two identical purchases on the same day.
4. Turn on **Save closing balance** to record the dated total. CSV imports suggest a value only when the latest date has a single distinct readable balance and the currency column is consistent. Check the amount and use a balance date no later than today. Edit any existing balance for that date in Accounts.
5. Check the selected count, then save. The first CSV example adds RM3,200 of income and RM12.50 of spending. The RM50 top-up is a transfer. Saving its closing balance records RM3,437.50 for that account on 3 March.

Each file is limited to 10 MiB, 5,000 transaction rows and 2 million characters of text. PDFs can have up to 100 pages. Split larger exports before importing.
