// Delete data of a shop: choose the shop, tick what goes, look at what that means, and type the shop's name.
// Nothing on this page is saved. The braces keep these names apart from those of other pages.
{
	const LISTS = { item: "items", customer: "customers", method: "methods", phone: "phones" };
	const CHOICES = ["all_sales", "with_sales", "stock", "users"];
	const FILTERS = ["start", "end", "person", "status"];

	const call = async (method, args) => (await frappe.call({ method: `mii.manage.${method}`, args, freeze: true })).message;
	const text = (value) => frappe.utils.escape_html(String(value ?? ""));
	const money = (ngwee) => `K${format_number(ngwee / 100, "#,###.##", 2)}`;
	const day = (date, days = 0) => { const [y, m, d] = date.split("-").map(Number); return new Date(y, m - 1, d + days).getTime(); };
	const area = (frm, field) => frm.fields_dict[field].$wrapper;
	const ticked = (frm, field) => area(frm, field).find("input[data-id]:checked").toArray().map((e) => e.dataset.id);

	const on = { refresh, team: load, all_sales: clean };
	for (const field of FILTERS) on[field] = find;
	for (const field of ["with_sales", "stock", "users"]) on[field] = clean;
	frappe.ui.form.on("Mii Settings", on);

	/** This page has nothing to save, so it should not say that something isn't. */
	function clean(frm) {
		frm.doc.__unsaved = 0;
		frm.page.clear_indicator();
	}

	async function refresh(frm) {
		frm.disable_save();
		frm.set_query("team", () => ({ filters: { removed: 0 } }));
		frm.page.set_primary_action(__("Next"), () => next(frm));
		frm.add_custom_button(__("Tick everything"), () => everything(frm));
		frm.add_custom_button(__("Deleted data"), () => frappe.set_route("List", "Mii Deletion", frm.doc.team ? { team: frm.doc.team } : {}));
		frm.add_custom_button(__("Delete the whole shop"), () => whole_shop(frm));
		const asked = frappe.route_options?.team;
		frappe.route_options = null;
		const shops = asked ? [] : await frappe.db.get_list("Mii Team", { filters: { removed: 0 }, limit: 2 });
		const team = asked || frm.doc.team || (shops.length === 1 ? shops[0].name : null);
		if (team && team !== frm.doc.team) await frm.set_value("team", team);
		else load(frm);
	}

	async function load(frm) {
		const team = frm.doc.team;
		for (const field of [...CHOICES, ...FILTERS]) frm.doc[field] = null;
		frm.refresh_fields();
		clean(frm);
		frm.mii = null;
		if (!team) return area(frm, "note").html(`<p class="text-muted">${__("Choose a shop to see what it has.")}</p>`);
		const [{ message: shop }, data] = await Promise.all([frappe.db.get_value("Mii Team", team, "team_name"), call("shop_data", { team })]);
		if (team !== frm.doc.team) return;
		frm.mii = { name: shop.team_name, data, sales: [], asked: 0 };
		area(frm, "note").html(`<div class="alert alert-warning">${__("Real sales can be in here too. Look before you tick. Nothing is deleted until you confirm.")}</div>`);
		const used = (x) => (x.sales ? (x.sales === 1 ? __("in 1 sale") : __("in {0} sales", [x.sales])) : __("in no sale"));
		for (const kind of ["item", "customer", "method"]) list(frm, LISTS[kind], data[kind], used);
		list(frm, "phones", data.phones, (p) => (p.seen ? __("last seen {0}", [frappe.datetime.prettyDate(p.seen)]) : __("not seen yet")));
		area(frm, "phones").append(`<p class="help-box small text-muted">${__("A phone that is cut off keeps what it has, but shares nothing any more. It can join again with a code.")}</p>`);
		await find(frm);
	}

	const tick = (id, label) => `<input type="checkbox" ${id === null ? 'class="all"' : `data-id="${text(id)}"`} aria-label="${text(label)}">`;

	function list(frm, field, rows, about) {
		const at = area(frm, field);
		at.html(rows.length ? `<div style="max-height: 40vh; overflow: auto">
			<label class="d-block">${tick(null, __("Tick all"))} <b>${__("All {0}", [rows.length])}</b></label>
			${rows.map((x) => `<label class="d-block">${tick(x.id, x.name)} ${text(x.name)} <span class="text-muted">${text(about(x))}</span></label>`).join("")}</div>`
			: `<p class="text-muted">${__("None")}</p>`);
		tick_all(at);
	}

	/** Makes the box at the top tick the others, and follow them. */
	function tick_all(at, changed = () => {}) {
		const boxes = at.find("input[data-id]");
		const all = at.find(".all");
		all.on("change", () => { boxes.prop("checked", all.prop("checked")); changed(); });
		boxes.on("change", () => { all.prop("checked", boxes.toArray().every((b) => b.checked)); changed(); });
	}

	async function find(frm) {
		clean(frm);
		const mii = frm.mii, d = frm.doc;
		if (!mii) return;
		const mine = ++mii.asked;
		const found = await call("find_sales", { team: d.team, start: d.start ? day(d.start) : null, end: d.end ? day(d.end, 1) : null, person: d.person || null, status: d.status || null });
		if (mii !== frm.mii || mine !== mii.asked) return;
		mii.sales = found.sales;
		frm.set_df_property("person", "options", ["", ...found.people]);
		const at = area(frm, "sales");
		const more = found.count > found.sales.length ? `<p class="text-danger">${__("Only the newest {0} of {1} are shown. Choose a shorter period to see the others.", [found.sales.length, found.count])}</p>` : "";
		at.html(found.sales.length ? `${more}
			<div style="max-height: 40vh; overflow: auto"><table class="table table-sm">
				<thead><tr><th>${tick(null, __("Tick all"))}</th><th>${__("Time")}</th><th>${__("Sold by")}</th><th>${__("Customer")}</th><th>${__("Items")}</th><th>${__("Status")}</th><th class="text-right">${__("Total")}</th></tr></thead>
				<tbody>${found.sales.map((s) => `<tr><td>${tick(s.id, s.items)}</td><td class="text-nowrap">${new Date(s.at).toLocaleString()}</td><td>${text(s.person)}</td><td>${text(s.customer)}</td><td>${text(s.items)}</td><td>${text(s.status)}</td><td class="text-right">${money(s.total)}</td></tr>`).join("")}</tbody>
			</table></div><p class="picked text-muted"></p>` : `<p class="text-muted">${__("No sales fit.")}</p>`);
		const count = () => {
			const chosen = chosen_sales(frm);
			at.find(".picked").text(__("{0} of {1} ticked, {2}", [chosen.length, found.sales.length, money(chosen.reduce((sum, s) => sum + s.total, 0))]));
		};
		tick_all(at, count);
		count();
	}

	function chosen_sales(frm) {
		const ids = new Set(ticked(frm, "sales"));
		return frm.mii.sales.filter((s) => ids.has(s.id));
	}

	function everything(frm) {
		if (!frm.mii) return frappe.msgprint(__("Choose a shop first."));
		for (const field of ["all_sales", "stock", "users"]) frm.doc[field] = 1;
		frm.refresh_fields();
		frm.layout.refresh_dependency();
		for (const kind of ["item", "customer", "method"]) area(frm, LISTS[kind]).find("input").prop("checked", true);
		clean(frm);
		frappe.show_alert(__("Everything is ticked, except cutting off phones."));
	}

	async function next(frm) {
		if (!frm.mii) return frappe.msgprint(__("Choose a shop first."));
		const d = frm.doc, { data } = frm.mii;
		const picks = { sale: d.all_sales ? "all" : Object.fromEntries(chosen_sales(frm).map((s) => [s.id, s.rev])), stock: d.stock ? "all" : null };
		for (const kind of ["item", "customer", "method"]) picks[kind] = ticked(frm, LISTS[kind]);
		const args = { team: d.team, picks: JSON.stringify(picks), upto: data.upto, with_sales: d.with_sales ? 1 : 0, users: d.users ? 1 : 0, phones: JSON.stringify(ticked(frm, "phones")) };
		const plan = await call("preview", args);
		const kept = plan.kept.length ? __("Kept, because a sale that stays needs them: {0}. To delete them too, tick those sales or \"Also delete every sale…\".", [plan.kept.join(", ")]) : null;
		if (!plan.count) return frappe.msgprint(kept ? text(kept) : __("Tick what to delete first."));
		const notes = [];
		if (plan.copy) notes.push(__("It disappears from every phone of this shop. A copy stays here, under Deleted data, and can be put back."));
		if (plan.names.length) notes.push(__("Items, customers and payment methods that go: {0}.", [plan.names.join(", ")]));
		if (kept) notes.push(kept);
		if (plan.more_sales) notes.push(__("{0} of these sales you did not tick yourself. They go because they have something you ticked.", [plan.more_sales]));
		if (plan.users) notes.push(__("Users and PINs cannot be put back. Every phone with Mii 0.6.2 or newer asks for a new first user."));
		if (plan.phones) notes.push(__("A phone that is cut off keeps what it already has, also what you delete here."));
		if (plan.erpnext) notes.push(__("This shop sends its sales to ERPNext. The invoices and payments of these sales are cancelled there."));
		if (plan.changed) notes.push(__("{0} of the ticked sales changed since you opened the list and are left alone.", [plan.changed]));
		confirm_with_name(frm, __("Delete {0}?", [plan.what]), notes, __("Delete"), async (confirm) => {
			await call("delete", { ...args, confirm });
			frappe.show_alert({ message: __("Deleted. Phones follow within seconds."), indicator: "green" });
			await load(frm);
		});
	}

	function whole_shop(frm) {
		if (!frm.mii) return frappe.msgprint(__("Choose a shop first."));
		confirm_with_name(frm, __("Delete the whole shop?"), [
			__("All its phones stop sharing at once. They keep the sales they already have, but nothing new is saved here."),
			__("A copy stays here, under Deleted data, and can be put back. What ERPNext already has stays there."),
		], __("Delete the whole shop"), async (confirm) => {
			await call("delete_shop", { team: frm.doc.team, confirm });
			await frm.set_value("team", null);
		});
	}

	function confirm_with_name(frm, title, notes, label, action) {
		const dialog = new frappe.ui.Dialog({
			title: __("Are you sure?"),
			fields: [
				{ fieldtype: "HTML", fieldname: "warning", options: `<div class="alert alert-danger"><b>${text(title)}</b>${notes.map((n) => `<p class="mb-0 mt-2">${text(n)}</p>`).join("")}</div>` },
				{ fieldtype: "Data", fieldname: "confirm", label: __("Type the shop's name to confirm: {0}", [text(frm.mii.name)]), reqd: 1 },
			],
			primary_action_label: label,
			primary_action: async ({ confirm }) => { await action(confirm); dialog.hide(); },
		});
		dialog.get_primary_btn().removeClass("btn-primary").addClass("btn-danger");
		dialog.show();
	}
}
