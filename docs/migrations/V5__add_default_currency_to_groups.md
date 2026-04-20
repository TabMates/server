# V5 – Add `default_currency` to groups

**Migration file:** `V5__add_default_currency_to_groups.sql`

## Summary

Adds a `default_currency VARCHAR(3) NOT NULL DEFAULT 'EUR'` column to `group_service.groups`.

The column stores an ISO 4217 currency code (e.g., `EUR`, `USD`, `PLN`). It is mapped in `GroupEntity` via `CurrencyConverter` and exposed through the full API chain.

## Affected column

| Table                  | Column             | Type         | Nullable | Default |
|------------------------|--------------------|--------------|----------|---------|
| `group_service.groups` | `default_currency` | `VARCHAR(3)` | NO       | `EUR`   |

## Notes

- Existing groups receive `EUR` as their default currency. This can be changed by calling `PATCH /api/group/{groupId}`.
- The `default_currency` field is now required in `POST /api/group` and `PATCH /api/group/{groupId}` request bodies.
- Input is validated as a valid ISO 4217 code via the `@ValidCurrency` constraint.

