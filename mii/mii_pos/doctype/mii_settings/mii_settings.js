// E-mail and the Android app, for all shops together. And for one shop: connect it to the ERPNext on this site, or delete data
// of it: choose the shop, tick what goes, look at what that means, and type the shop's name.
// What is chosen to delete is never saved. The braces keep these names apart from those of other pages.
{
	const LISTS = { item: "items", customer: "customers", method: "methods", phone: "phones" };
	const CHOICES = ["all_sales", "with_sales", "stock", "shifts", "expenses", "taxes", "users"];

	const call = async (method, args) => (await frappe.call({ method: `mii.manage.${method}`, args, freeze: true })).message;
	const text = (value) => frappe.utils.escape_html(String(value ?? ""));
	const area = (frm, field) => frm.fields_dict[field].$wrapper;
	const ticked = (frm, field) => area(frm, field).find("input[data-id]:checked").toArray().map((e) => e.dataset.id);

	const SAVED = ["email_account", "email_paused", "shop_limit", "total_limit", "bill_subject", "bill_message", "receipt_subject", "receipt_message", "live_apk", "live_notes", "test_apk", "test_notes"];

	const on = {
		refresh, team: load, next_step: next,
		onload_post_render: (frm) => { frm.mii_changed = false; },
		after_save: (frm) => { frm.mii_changed = false; },
		bill_preview: (frm) => preview(frm, "bill"),
		receipt_preview: (frm) => preview(frm, "receipt"),
	};
	for (const field of CHOICES) on[field] = clean;
	for (const field of SAVED) on[field] = (frm) => { frm.mii_changed = true; };
	frappe.ui.form.on("Mii Settings", on);

	/** What to delete is nothing to save, so the page should not say that it isn't, unless a setting was changed too. */
	function clean(frm) {
		if (frm.mii_changed) return;
		frm.doc.__unsaved = 0;
		frm.page.clear_indicator();
	}

	async function refresh(frm) {
		frm.set_query("team", () => ({ filters: { removed: 0 } }));
		frm.set_query("email_account", () => ({ filters: { enable_outgoing: 1 } }));
		const shop = __("A shop");
		frm.add_custom_button(__("Connect ERPNext"), () => erpnext(frm), shop);
		frm.add_custom_button(__("Tick everything to delete"), () => everything(frm), shop);
		frm.add_custom_button(__("Deleted data"), () => frappe.set_route("List", "Mii Deletion", frm.doc.team ? { team: frm.doc.team } : {}), shop);
		frm.add_custom_button(__("Delete the whole shop"), () => whole_shop(frm), shop);
		const asked = frappe.route_options?.team;
		frappe.route_options = null;
		if (asked) frm.get_field("team").tab?.set_active();
		call("email_state", {}).then(({ from }) => area(frm, "email_state").html(from
			? `<p class="text-muted">${__("E-mails go out from {0}.", [text(from)])}</p>`
			: `<div class="alert alert-warning">${frm.doc.email_paused ? __("Nothing is sent now.") : __("There is no outgoing Email Account yet. Add one with a tick at Default Outgoing. Until then the phones use their own mail app.")} <a href="/app/email-account">${__("Email Accounts")}</a></div>`));
		const shops = asked ? [] : await frappe.db.get_list("Mii Team", { filters: { removed: 0 }, limit: 2 });
		const team = asked || frm.doc.team || (shops.length === 1 ? shops[0].name : null);
		if (team && team !== frm.doc.team) await frm.set_value("team", team);
		else load(frm);
	}

	async function load(frm) {
		const team = frm.doc.team;
		for (const field of CHOICES) frm.doc[field] = null;
		frm.refresh_fields();
		clean(frm);
		frm.mii = null;
		if (!team) return area(frm, "note").html(`<p class="text-muted">${__("Choose a shop to see what it has.")}</p>`);
		const [{ message: shop }, data] = await Promise.all([frappe.db.get_value("Mii Team", team, "team_name"), call("shop_data", { team })]);
		if (team !== frm.doc.team) return;
		frm.mii = { name: shop.team_name, data };
		area(frm, "note").html(`<div class="alert alert-warning">${__("Real sales can be in here too. Look before you tick. Nothing is deleted until you confirm.")}</div>`);
		area(frm, "sales").html(`<p>${data.sales === 1 ? __("This shop has 1 sale.") : __("This shop has {0} sales.", [data.sales])} <a href="#">${__("Delete single sales in the list")}</a></p>`)
			.find("a").on("click", (e) => { e.preventDefault(); frappe.set_route("List", "Mii Record", { team, kind: "sale", gone: 0 }); });
		const used = (x) => (x.sales ? (x.sales === 1 ? __("in 1 sale") : __("in {0} sales", [x.sales])) : __("in no sale"));
		for (const kind of ["item", "customer", "method"]) list(frm, LISTS[kind], data[kind], used);
		list(frm, "phones", data.phones, (p) => (p.seen ? __("last seen {0}", [frappe.datetime.prettyDate(p.seen)]) : __("not seen yet")));
		area(frm, "phones").append(`<p class="help-box small text-muted">${__("A phone that is cut off keeps what it has, but shares nothing any more. It can join again with a code.")}</p>`);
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
	function tick_all(at) {
		const boxes = at.find("input[data-id]");
		const all = at.find(".all");
		all.on("change", () => { boxes.prop("checked", all.prop("checked")); });
		boxes.on("change", () => { all.prop("checked", boxes.toArray().every((b) => b.checked)); });
	}

	function everything(frm) {
		frm.get_field("team").tab?.set_active();
		if (!frm.mii) return frappe.msgprint(__("Choose a shop first."));
		for (const field of ["all_sales", "stock", "shifts", "expenses", "taxes", "users"]) frm.doc[field] = 1;
		frm.refresh_fields();
		for (const kind of ["item", "customer", "method"]) area(frm, LISTS[kind]).find("input").prop("checked", true);
		clean(frm);
		frappe.show_alert(__("Everything is ticked, except cutting off phones."));
	}

	async function next(frm) {
		if (!frm.mii) return frappe.msgprint(__("Choose a shop first."));
		const d = frm.doc, { data } = frm.mii;
		const picks = { sale: d.all_sales ? "all" : null, stock: d.stock ? "all" : null, shift: d.shifts ? "all" : null, expense: d.expenses ? "all" : null, tax: d.taxes ? "all" : null };
		for (const kind of ["item", "customer", "method"]) picks[kind] = ticked(frm, LISTS[kind]);
		const args = { team: d.team, picks: JSON.stringify(picks), upto: data.upto, with_sales: d.with_sales ? 1 : 0, users: d.users ? 1 : 0, phones: JSON.stringify(ticked(frm, "phones")) };
		const plan = await call("preview", args);
		const kept = plan.kept.length ? __("Kept, because a sale that stays needs them: {0}. To delete them too, tick \"All sales\" or \"Also delete every sale…\".", [plan.kept.join(", ")]) : null;
		if (!plan.count) return frappe.msgprint(kept ? text(kept) : __("Tick what to delete first."));
		const notes = [];
		if (plan.copy) notes.push(__("It disappears from every phone of this shop. A copy stays here, under Deleted data, and can be put back."));
		if (plan.names.length) notes.push(__("Items, customers and payment methods that go: {0}.", [plan.names.join(", ")]));
		if (kept) notes.push(kept);
		if (plan.more_sales) notes.push(__("{0} of these sales go because they have something you ticked.", [plan.more_sales]));
		if (plan.users) notes.push(__("Users and PINs cannot be put back. Every phone with Mii 0.6.2 or newer asks for a new first user."));
		if (plan.phones) notes.push(__("A phone that is cut off keeps what it already has, also what you delete here."));
		if (plan.erpnext) notes.push(__("This shop sends its sales to ERPNext. The invoices and payments of these sales are cancelled there."));
		confirm_with_name(frm, __("Delete {0}?", [plan.what]), notes, __("Delete"), async (confirm) => {
			await call("delete", { ...args, confirm });
			frappe.show_alert({ message: __("Deleted. Phones follow within seconds."), indicator: "green" });
			await load(frm);
		});
	}

	/** How an e-mail looks with the templates as they are on the page. It is sent to nobody. */
	async function preview(frm, kind) {
		const mail = await call("preview_email", { kind, subject: frm.doc[`${kind}_subject`], message: frm.doc[`${kind}_message`] });
		const dialog = new frappe.ui.Dialog({ title: text(mail.subject), fields: [{ fieldtype: "HTML", fieldname: "mail" }] });
		const page = document.createElement("iframe");
		page.setAttribute("sandbox", ""); // nothing in a template can reach this page
		page.style.cssText = "width: 100%; height: 50vh; border: 0; background: #fff";
		page.srcdoc = `<body style="font: 15px sans-serif; margin: 16px">${mail.message}</body>`;
		dialog.fields_dict.mail.$wrapper.append(page);
		dialog.show();
	}

	/** Connects the shop to the ERPNext on this site, with the rights of the user who does it. */
	async function erpnext(frm) {
		if (!frm.mii) frm.get_field("team").tab?.set_active();
		if (!frm.mii) return frappe.msgprint(__("Choose a shop first."));
		const team = frm.doc.team;
		const { here, link, companies } = await call("erpnext_here", { team });
		if (!here) return frappe.msgprint(__("ERPNext is not installed on this site. To use one on another site, open Mii on a phone: More, ERPNext."));
		if (link && !link.user) return frappe.msgprint(__("This shop is connected to {0}. Disconnect it on a phone first: More, ERPNext.", [text(link.url)]));
		const now = companies.find((c) => c.name === link?.company) || companies[0];
		let shown = now.name;
		const none = { value: "", label: __("Not from ERPNext") };
		const lists = (c) => ({ price_list: [none, ...c.price_lists], warehouse: [none, ...c.warehouses] });
		const dialog = new frappe.ui.Dialog({
			title: __("Connect {0} to ERPNext", [text(frm.mii.name)]),
			fields: [
				{ fieldtype: "Select", fieldname: "company", label: __("Company"), options: companies.map((c) => c.name), default: now.name, reqd: 1,
					change: () => {
						const c = companies.find((x) => x.name === dialog.get_value("company"));
						if (!c || c.name === shown) return; // also called when the dialog fills itself in
						shown = c.name;
						for (const [field, options] of Object.entries(lists(c))) { dialog.set_df_property(field, "options", options); dialog.set_value(field, ""); }
					} },
				{ fieldtype: "Select", fieldname: "price_list", label: __("Items and prices from"), options: lists(now).price_list, default: link?.price_list || "",
					description: __("Phones sell the items that have a price in this list. Customers and payment methods come along.") },
				{ fieldtype: "Select", fieldname: "warehouse", label: __("Stock from"), options: lists(now).warehouse, default: link?.warehouse || "",
					description: __("Phones show what is in this warehouse, and each new sale is taken out of it.") },
				{ fieldtype: "HTML", options: `<p class="text-muted">${__("Sales arrive as Sales Invoices, made with your rights ({0}).", [text(frappe.session.user)])}</p>` },
			],
			primary_action_label: link ? __("Save") : __("Connect"),
			primary_action: async (values) => {
				await call("connect_here", { team, ...values });
				dialog.hide();
				frappe.show_alert({ message: __("Connected. Phones follow within seconds."), indicator: "green" });
			},
		});
		if (link) dialog.set_secondary_action(async () => {
			await call("disconnect_erpnext", { team });
			dialog.hide();
			frappe.show_alert(__("Disconnected. What ERPNext has stays there."));
		}), dialog.set_secondary_action_label(__("Disconnect"));
		dialog.show();
	}

	function whole_shop(frm) {
		frm.get_field("team").tab?.set_active();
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
