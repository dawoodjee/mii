"""The tax in a sale, worked out exactly as on the phones: see phone/src/commonMain/kotlin/mii/Tax.kt."""


def _divide(a, b):
	return (a + b // 2) // b


def of(sale):
	"""The taxes of a sale, each with its amount in hundredths. Each is rounded once for the whole sale."""
	sums = {}
	for line in sale["lines"]:
		if t := line.get("tax"):
			key = (t["name"], int(t["rate"]), bool(t["included"]))
			sums[key] = sums.get(key, 0) + line["rate"] * line["qty"]
	return [
		{"name": name, "rate": rate, "included": included, "amount": sum - _divide(sum * 10_000, 10_000 + rate) if included else _divide(sum * rate, 10_000)}
		for (name, rate, included), sum in sums.items()
	]


def total(sale):
	"""What the customer pays, in hundredths."""
	return sum(line["rate"] * line["qty"] for line in sale["lines"]) + sum(t["amount"] for t in of(sale) if not t["included"])


def received(sale):
	"""What came in after the sale was closed, in hundredths, without what was taken back."""
	return sum(p["amount"] for p in sale.get("installments") or [] if not p.get("cancelled"))
