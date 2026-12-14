# Connecting brokers in Kafra

In **Wealth → Accounts**, choose a broker and tap **Manage connection**. A successful connection imports each authorized account's value, cash and any reported positions. Only the account value contributes to net worth. Investment purchases, sales and gains do not appear as household spending. Use an existing account when importing a statement to avoid counting a manually entered balance twice.

## Interactive Brokers

1. In IBKR Client Portal, open **Performance & Reports → Flex Queries**. [Create an Activity Flex Query](https://www.ibkrguides.com/clientportal/performanceandstatements/activityflex.htm) for the accounts you want to track. Choose **Last Business Day**, **XML**, dates in **YYYYMMDD** format and numbers without thousands separators.
2. In [Account Information](https://ibkrguides.com/reportingreference/reportguide/account%20information%20activity%20flex.htm), select **Account ID** and **Currency**. In [Net Asset Value (NAV) Summary in Base](https://ibkrguides.com/reportingreference/reportguide/net%20asset%20value%20%28nav%29%20summary%20in%20base.htm), select **Report Date**, **Total** and **Cash**.
3. For holdings, include [Open Positions](https://ibkrguides.com/reportingreference/reportguide/open%20positionsfq.htm) at the **Summary** level. Include **Symbol**, **Currency**, **Quantity**, **Position Value**, **Report Date**, **Level of Detail** and **FIFO Unrealized PNL**.
4. Save and note the query ID. [Enable Flex Web Service](https://www.ibkrguides.com/clientportal/performanceandstatements/flex-web-service.htm) and generate a token. Enter both values in Kafra. A token restricted to one IP address will fail when the phone uses another address.

Kafra requests Flex reports directly over HTTPS and waits for IBKR to generate them. The reported date can precede the phone's date, especially on weekends. If a report takes too long, retry later. Reconnect with a new token when it expires.

## moomoo

1. Tap **Sign in with moomoo**. The external browser opens moomoo's authorization page. Select the accounts to include and grant only **trade:read**. Disable write permissions.
2. After authorization, return to the app within five minutes. If Android closes Kafra while you are in the browser, start sign-in again.
3. Check the imported balances against the [account funds](https://open.moomoo.com/api/trading/account/get-funds) and [positions](https://open.moomoo.com/api/trading/account/get-positions) shown by your broker. Kafra requests funds in MYR and keeps each position in its trading currency. Availability depends on your account's OpenAPI permissions.

Kafra uses [OAuth 2.1 with PKCE](https://open.moomoo.com/api/overview/getting-started) and a temporary callback on the device's loopback address. It checks the returned state and permission scopes before using a token. It rejects write access. No desktop gateway or trading password in Kafra is required. Reconnect if the authorization expires or is revoked.

## Rates and refresh

Use **Refresh** in Wealth to update connected brokers and exchange rates. Android also schedules a daily refresh when online. Check the last successful update in each connection panel. A failed request leaves the previous balances in place. Broker reports are limited to 8 MiB per response. If your account is unsupported, use manual valuations.

**MYR exchange rates** shows the [Bank Negara Malaysia midrates](https://api.bnm.gov.my/public/exchange-rate) and their date. Amounts quoted per 100 units are converted to ringgit per unit. Kafra tries the latest 17:00 session when the current session omits USD midrates. These are reference rates. Your actual currency conversion may vary.

## Privacy and removal

Kafra stores tokens in its encrypted local database and excludes them from exported backups. Broker snapshots include a masked account suffix and a stable hash for matching future reports. **Disconnect** removes local credentials and preserves saved history. To revoke authorization at the source, invalidate the IBKR Flex token or revoke moomoo access in the broker's settings. If you grant access to fewer accounts later, previous valuations remain until removed from Wealth.

## Verification

The broker unit tests use synthetic reports. For a live check, connect on your own device and compare the reported account date, total, cash and a holding against the broker's app. Refresh again on the same date and check that net worth stays unchanged if the prices and exchange rates have not changed. Then disable networking and refresh. Check that the previous balances remain visible and each affected connection shows an error. Avoid sharing real reports, account numbers or tokens in tickets or screenshots.
