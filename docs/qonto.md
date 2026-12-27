# Qonto

Bankbote can read the bank accounts of **Qonto organizations** directly through Qonto's Business API, without a Hibiscus Server in between. Each organization is a source of its own; its accounts are accounts with an IBAN and go to ERPNext exactly like the accounts of a Hibiscus Server.

> **The Qonto source has never run against a real Qonto account.** It follows Qonto's documentation, and its tests run against the fake server `FakeQonto`, which answers as that documentation says. Everything that only a real account can settle is listed under [Not checked against a real Qonto account](#not-checked-against-a-real-qonto-account). Before the first run with an organization of your own, go through the [checklist](#checklist-before-the-first-real-run) against a copy of the ERPNext site.

## Configuration

One entry under `bankbote.qonto.organizations` per organization at Qonto, with a name of your choice and the two parts of the organization's API key as files. The keys and their checks: [Configuration](configuration.md#qonto).

```yaml
bankbote:
  qonto:
    organizations:
      - name: unternehmen-a
        login-file: /run/secrets/qonto-a/login
        secret-key-file: /run/secrets/qonto-a/secret-key
      - name: unternehmen-b
        login-file: /run/secrets/qonto-b/login
        secret-key-file: /run/secrets/qonto-b/secret-key
  accounts:
    - iban: DE17123456780000000001
      qonto: unternehmen-a
      target: unternehmen-a
    - iban: DE87123456780000000002
      qonto: unternehmen-b
      target: unternehmen-b
    - iban: DE60123456780000000003   # without qonto: an account at Hibiscus Server
      target: unternehmen-a
```

- **The API key** is the pair of *login* and *secret key* that Qonto shows in the web app in the settings under *Integrations and Partnerships*, *API key*. Write each into a file with one line. The key reads everything of the organization that the API offers; Bankbote calls two endpoints with `GET` and nothing else, see [Reading](#reading-accounts).
- **An account** names its IBAN and, with `qonto`, the organization that holds it. An account with `qonto` belongs to exactly that organization, an account with an IBAN and without `qonto` to Hibiscus Server. Bankbote delivers an account only from the source the configuration gives it to, and a source that cannot be read holds back only its own accounts. Every organization needs at least one account, and `qonto` must name a configured organization, see [Configuration](configuration.md#accounts).
- **A source is called** `qonto-<name>` in the log, the report and the health output, for example `qonto-unternehmen-a`. The name is yours; nothing Qonto says about the organization is shown.
- **Without Hibiscus Server:** Bankbote starts with `bankbote.qonto` alone. There are then no statements (`bankbote.statements` needs `bankbote.hibiscus`) and no notifications, so the schedule and `POST /run` start the runs.

## Setting up in ERPNext

In ERPNext, nothing differs from an account of a bank behind Hibiscus Server: the company's ERPNext needs a **Bank Account** with the IBAN of the Qonto account, marked as a company account, with a ledger account in euros. Bankbote finds it through the IBAN. See [Operation](operation.md#qonto).

## Fields in ERPNext

Every completed transaction of Qonto becomes one submitted Bank Transaction.

| Field in ERPNext | From Qonto | Remark |
|---|---|---|
| `date` | `settled_at` | the day in `bankbote.time-zone` |
| `deposit` / `withdrawal` | `amount_cents`, `side` | the cents as an exact decimal number with the decimals of the currency; `credit` is a deposit, `debit` a withdrawal. The floating-point `amount` is never read |
| `currency` | `currency` of the bank account | a transaction in another currency than its account is not delivered |
| `description` | `reference`, `note`, `operation_type` | one per line, without empty and repeated lines |
| `reference_number` | `transaction_id` | Qonto's readable id of the transaction, such as `example-gmbh-1234-1-transaction-42`; left empty when longer than 140 characters |
| `transaction_type` | `operation_type` | such as `transfer`, `income`, `card`, `direct_debit`; cut to 50 characters like every type |
| `bank_party_name` | `label` | the counterparty as Qonto names it |
| `bank_party_iban` | `counterparty_account_number` of `transfer`, `income`, `swift_income`, `direct_debit` or `direct_debit_collection` | only when `counterparty_account_number_format` is `IBAN` |
| `transaction_id` | `id` | not the id itself: the fixed id of Bankbote, of kind `p`, computed from the IBAN, the day of `created_at` in UTC, the amount and Qonto's `id`, see [Architecture](architecture.md) |

Not delivered: the value date (Qonto names none), the structured bank data of the Bankbote app (end-to-end reference, mandate reference, creditor id, codes; see [below](#structured-bank-data)), attachments, labels, VAT amounts, categories, the card and the person who initiated the transaction.

### Structured bank data

The app's fields stay empty for a Qonto row. Qonto's `direct_debit` object carries `unique_mandate_reference`, but the example in the documentation shows a value there that has the form of a creditor identifier, and no field is documented for the end-to-end reference. Bankbote invents nothing: until a real account shows what the fields hold, none of them is transferred.

### Which day identifies a transaction

The fixed `transaction_id` uses the UTC day of `created_at`, not the booking date: `created_at` is set once, while `settled_at` exists only for a completed transaction and is not documented to stay the same. The booking date in ERPNext is still the day of `settled_at`.

## What is delivered and what is not

| Status at Qonto | Bankbote |
|---|---|
| `completed` | delivered, by `settled_at` within the window |
| `pending` | counted as `pending` in the report, never delivered; delivered by a later run once it is completed |
| `declined` | counted as `denied`, never delivered |
| `reversed` | never delivered, and reported as a transaction that cannot be read, which makes the account unsuccessful for as long as the reversal lies in the window. The log says `is reversed: Qonto took it back after completing it, so what was delivered of it before must be checked by hand` |

A reversed transaction may have been delivered as completed by an earlier run. Bankbote never changes or cancels a Bank Transaction it delivered, and Qonto does not document whether the reversal appears as a transaction of its own. So a person decides: look at the account at Qonto and, if the money did not move, cancel the Bank Transaction in ERPNext. The message disappears when the reversal is older than the window.

A transaction that cannot be read safely is never delivered and counts as `failed`: no `id` that is a UUID, another `bank_account_id` than the account asked for, no readable `settled_at` or `created_at`, `amount_cents` that is not a whole number of zero or more, a `side` that is neither `credit` nor `debit`, or another currency than the account. The log names it by its position in the answer and the reason, never by an id or a content.

## Limits and errors of the source

- **Window:** every run reads from the start of the first day of the window (`lookback-days`, or `backfill-from`) in `bankbote.time-zone` until now: completed transactions by `settled_at`, the others by `updated_at`.
- **Ten thousand transactions per search.** Qonto lists at most 10,000 transactions per search. Bankbote never asks beyond them: when a range holds more, it halves the range, down to one minute; a minute with more than 10,000 transactions fails the account (`holds more than the 10000 transactions it lists, even in the shortest range Bankbote asks for`). The search for pending, declined and reversed transactions is not split.
- **A list that changes while it is read** (another total on a later page) fails the account for this run rather than risk a transaction that slipped between two pages.
- **Rate limit:** on HTTP 429, Bankbote waits one second, then twice as long each time, for at most `rate-limit-wait` per call; on HTTP 503 with `Retry-After` in seconds, it waits that long, within the same limit. After that the call fails.
- **A refused key** (HTTP 401 or 403) fails the organization: `Qonto for organization unternehmen-b refused the login and secret key (HTTP 401)`. Qonto throttles an address after 200 refused requests in an hour; Bankbote makes one request per run and organization in that case.
- **Other answers** (HTTP 5xx, a redirect, an answer that is no JSON object or larger than 16 MiB, a list that does not match its own counts) fail the organization or the account with the HTTP status and Qonto's error code, never with a text of the answer.
- **An organization that cannot be read fails only its own accounts** (`the source qonto-unternehmen-b could not be read in this run`). Hibiscus Server, PayPal and the other organizations deliver in the same run, and the other way round: without Hibiscus Server, the accounts at Qonto still arrive. The run is unsuccessful and is repeated once, see [Operation](operation.md#a-source-fails).
- **An account that the organization does not list** (closed long ago, a wrong IBAN, the IBAN of another organization, a masked IBAN) is unsuccessful in every run: `the source qonto-unternehmen-b has no account with this IBAN`, on the line of the account with its masked IBAN. It is never silently empty.
- **An account that another source lists too.** Bankbote delivers an account only from the source it belongs to. When Hibiscus Server lists an IBAN that the configuration gives to an organization, or an organization lists an IBAN of Hibiscus Server or of another organization, that other account is never delivered; it appears in the report as unmapped at the source that listed it (`account DE87…0002 (id 7 at the source hibiscus) is mapped to no target`). Moving an account from one source to the other later delivers its transactions of the window a second time, since each source computes the fixed `transaction_id` its own way: move an account only together with a look at the window, or keep it where it is.
- **A masked IBAN.** Until Qonto has verified an organization, it masks the IBANs of its accounts with `X`. Such an account has no IBAN Bankbote can use: it is listed as unmapped without a key, and the source carries the note `1 account(s) have no valid IBAN and are not delivered; Qonto masks the IBAN until the organization is verified`. The configured account then fails as one the organization does not list.
- **Closed accounts** are read like active ones, so that the last transactions before closing still arrive. **External accounts** that an organization connected to Qonto are not asked for and never read.
- **No balance check.** Qonto reports balances, but Bankbote does not compare them; the report says `balance not checked`.
- **The sandbox is not supported.** Qonto's sandbox needs an additional header with a staging token, which Bankbote does not send.

## Checklist before the first real run

1. Use a copy of the ERPNext site, not the productive one.
2. Configure one organization and one account, `lookback-days` small, and start a run.
3. Compare, for a week of transactions, each Bank Transaction with Qonto's own list: date, amount and direction, counterparty, IBAN of the counterparty, description, reference.
4. Check the report: `found` against Qonto's count of completed transactions in the window, `pending` and `denied` against Qonto's list, `outside window` zero or small.
5. Start a second run: it must deliver nothing (`delivered 0`, `existing` as many as before).
6. Look at each item under [Not checked against a real Qonto account](#not-checked-against-a-real-qonto-account) with your data, and report what you see.

## Hosts and TLS

Bankbote talks to `https://thirdparty.qonto.com` and to no other host of Qonto; Qonto never calls Bankbote. The certificate is checked against the certificate authorities of the system. Another address needs `bankbote.qonto.certificate-authorities`, which is meant for tests and for a proxy with an authority of its own. Redirects are not followed. Every request carries `User-Agent: bankbote-connector`, because Qonto's troubleshooting page says that requests with the default user agent of some HTTP libraries are refused.

## Authentication

The header `Authorization: <login>:<secret-key>`, as it is, without a scheme and without Base64. Bankbote reads both files once at start, so a new key needs a restart. Neither value is ever in a log, a message or the health output.

## Reading accounts

`GET /v2/organization`, once per run. Bankbote reads `organization.bank_accounts[]` with `id`, `iban`, `currency` and `is_external_account`, and nothing else of the organization. External accounts are not requested (`include_external_accounts` is left at its default `false`); one that is listed anyway is skipped and counted in a note. An account is known inside Bankbote by its position in this list, never by Qonto's id.

## Reading transactions

`GET /v2/transactions` per account, with `bank_account_id`, `per_page=100` and `page` from 1:

- **Completed:** `status[]=completed`, `settled_at_from` and `settled_at_to`, `sort_by=settled_at:asc`.
- **The others:** `status[]=pending`, `status[]=declined`, `status[]=reversed`, `updated_at_from` and `updated_at_to`, `sort_by=updated_at:asc`.

The documentation does not say whether the bounds of a date filter belong to the range. Bankbote asks for one second more on each side and keeps only what lies in its own range, start included and end excluded; what it drops, it counts as `outside window`. Every page must carry `meta.total_count` and `meta.total_pages`, hold at most 100 transactions, and all pages together exactly `total_count` transactions.

## Errors and limits

| Answer | Bankbote |
|---|---|
| 401 `authorization_header_missing`, `authorization_token_invalid` | `refused the login and secret key (HTTP 401)` |
| 403 `forbidden` | `refused the request (HTTP 403)` |
| 422 `search_limit_reached`, or more than 10,000 in `total_count` | the range is halved, see above |
| 429 `too_many_requests` | wait and repeat within `rate-limit-wait` |
| 503 with `Retry-After` | wait and repeat within `rate-limit-wait`; without a readable `Retry-After`, a failure |
| other 4xx, such as 404 `not_found` for a bank account | `answered HTTP 404 not_found` |
| 3xx | `answered HTTP 302, a redirect, which Bankbote does not follow` |
| 5xx | `answered HTTP 500` with Qonto's error code when the answer names one |

Of an error, Bankbote shows the status and `errors[0].code` when it has the form of a code (lower case letters, digits and underscores); never `detail`, `source` or `trace_id`.

## The fake server

`testing/FakeQonto` serves both endpoints over HTTPS with the field names, parameters, defaults and errors of the pages below, and refuses what a real Qonto is documented to refuse. `testing/QontoFront` puts several organizations behind one address, chosen by the login. Its answers are checked against the documentation by hand; no schema validator is used. All of its data is invented.

## Evidence

Qonto's own documentation, retrieved on 2026-12-27:

| Page | What Bankbote takes from it |
|---|---|
| [API key](https://docs.qonto.com/guides/authentication/api-key) | the `Authorization` header of login and secret key, HTTP 401 for a wrong one |
| [Base URLs](https://docs.qonto.com/api-reference/business-api/introduction/base-urls) | the production host; the sandbox needs `X-Qonto-Staging-Token` |
| [Retrieve the authenticated organization and list bank accounts](https://docs.qonto.com/api-reference/business-api/organization-accounts/organizations/retrieve-the-authenticated-organization-and-list-bank-accounts) | `GET /v2/organization`, the fields of a bank account, `include_external_accounts`, the status `active` or `closed` |
| [List transactions](https://docs.qonto.com/api-reference/business-api/transactions-statements/transactions/list-transactions) | `GET /v2/transactions`, its parameters and defaults, the four statuses and what `reversed` means, `settled_at` only for a completed transaction, the limit of 10,000 with `search_limit_reached`, the errors 400, 401, 403, 404, 422 and 503 with `Retry-After`, the fields of a transaction and its nested objects |
| [Pagination](https://docs.qonto.com/api-reference/business-api/introduction/pagination) | `page`, `per_page` and the fields of `meta` |
| [Errors](https://docs.qonto.com/api-reference/business-api/introduction/errors) | `errors[]` with `code`, `detail` and `source`, and `trace_id` |
| [Rate limits](https://docs.qonto.com/api-reference/business-api/introduction/rate-limits) | HTTP 429 `too_many_requests` without `Retry-After`, the advice to back off from one second, the throttling after 200 refused requests in an hour |
| [Troubleshooting](https://docs.qonto.com/faq-articles/api-questions/api-questions-troubleshooting) | masked IBANs until the organization is verified, refused default user agents |
| [Deprecated organization endpoints](https://docs.qonto.com/guides/migrations/deprecated-organization-endpoints) | `/v2/organization` is the endpoint that stays |

## Not checked against a real Qonto account

Each item is an assumption of the code. Where a test states it, the test is named.

- **Whether the bounds of `settled_at_from`/`settled_at_to` and `updated_at_from`/`updated_at_to` belong to the range.** Bankbote works with both readings (`QontoClientTest.aRowSettledOutsideTheRangeIsCountedAndNotReturnedWhateverTheBoundsOfTheFilterMean`).
- **That several `status[]` values and a date filter on `updated_at` combine as the page says**, and that a status change always sets `updated_at`. If it did not, a reversal or a pending transaction could go unseen; a completed transaction would still be delivered.
- **What a reversal looks like.** Whether a reversed transaction keeps its `id`, whether the money that came back is a transaction of its own, and whether a delivered completed transaction can still become `reversed` after days (`QontoSourceTest.assumesNothingAboutAReversedTransactionAndReportsItAsUnreadable`).
- **That `id`, `created_at` and `amount_cents` of a completed transaction never change.** The fixed `transaction_id` is computed from them; if one changed, the transaction would be delivered a second time.
- **That `settled_at` of a completed transaction does not change** and is never later than the moment the transaction first shows as completed by more than the window. A transaction that is completed today with a `settled_at` before the window would be missed.
- **That `amount_cents` is never negative** and the direction is only in `side`. A negative value is refused as unreadable.
- **That every transaction carries `bank_account_id`** equal to the account asked for; otherwise it is refused as unreadable.
- **That every account is in euros**, as the documentation says, and that `currency` of a transaction is the currency of the account even for a payment in a foreign currency (`local_currency` then differs).
- **The exact form of a masked IBAN** and that a masked IBAN never passes the check of an IBAN.
- **Whether the transactions of a closed account can still be read**, or Qonto answers 404; that would fail that account for as long as it is configured.
- **The body of an HTTP 403 and of errors in general**: only the status and a code of the documented form are used.
- **`counterparty_account_number_format`**: that the value for an IBAN is exactly `IBAN`. With another spelling, the IBAN of the counterparty stays empty.
- **`unique_mandate_reference` and other SEPA data**: not transferred, see [Structured bank data](#structured-bank-data).
- **How `total_count` behaves while new transactions arrive.** A total that changes between two pages fails the account for that run (`QontoClientTest.aListThatChangesWhileItIsReadFailsClosed`); on a very busy account this could happen often.
- **Whether the user agent of the Java HTTP client would be refused.** Bankbote sends its own.
- **Rate limits in practice**: 15 requests per second and organization are documented; Bankbote makes its requests one after another and does not count them.
