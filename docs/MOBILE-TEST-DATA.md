# Mobile browsing test data

The composed Echo demo includes **Test Data → Test Orders** for testing the existing mobile app. These are synthetic records, separate from scanner captures and printer jobs.

| Table | Rows | Contents |
| --- | ---: | --- |
| Test Orders | 1,000 | 39 fields across Order overview, Customer, Shipping, Amounts, Warehouse, and Notes and audit |
| Order Items | 12,000 | 12 related items per order, grouped item and handling fields |
| Order History | 3,000 | Three related history entries per order |

Values exercise dates, timestamps, numbers, decimals, booleans, leading zeros, Unicode, multiline notes, long descriptions and empty optional fields. All customer information is fictional.

Open an order, scroll through its field groups, and open an item or history record from its related-record section. Table pages contain 25 records; related sections contain 10 records per page. Camera and gallery attachments use the selected record's normal Record Files permissions and upload lifecycle. A saved photo may remain awaiting server review.

The native preview uses standard QQQ metadata sections and direct association joins through the existing semantic query/get API. It supports read-only browsing; arbitrary widgets, nested editing and unsupported relationship definitions are not added by this fixture.

`MobileTestData` belongs only to `examples/echo/demo`. Startup adds missing H2 tables and missing synthetic rows without replacing existing rows or attachments. The scanner account can read these tables and attach photos; raw table edits remain refused. The basic Scan Capture demo does not install this dataset.

Verification uses separate databases, accounts and disposable application IDs. Updating the maintained demo must preserve its database, accounts, printer configuration and existing device enrollment.
