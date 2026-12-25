// The shop's page on the server: let a phone in, and delete test data.
frappe.ui.form.on("Mii Team", {
	refresh(frm) {
		if (frm.doc.removed) {
			frm.set_intro(__("This shop is deleted. Open Mii Deletion to put it back."), "red");
			return;
		}
		frm.add_custom_button(__("Let a new phone in"), () => join_code(frm));
		frm.add_custom_button(__("Delete test data"), () => choose(frm));
		frm.add_custom_button(__("Deleted data"), () => frappe.set_route("List", "Mii Deletion", { team: frm.doc.name }));
	},
});

const call = async (method, args) => (await frappe.call({ method: `mii.manage.${method}`, args, freeze: true })).message;
const text = (value) => frappe.utils.escape_html(String(value ?? ""));
const money = (ngwee) => `K${format_number(ngwee / 100, "#,###.##", 2)}`;

async function join_code(frm) {
	const { code } = await call("join_code", { team: frm.doc.name });
	frappe.msgprint({
		title: __("Let a new phone in"),
		message: `<p style="font-size: 32px; font-weight: 700; letter-spacing: 2px">${code.slice(0, 4)} ${code.slice(4)}</p>
			<p>${__("On the phone, open Mii POS, then More, then Join with a code. The code works once, for 10 minutes. The phone then gets all the items and sales of this shop.")}</p>`,
	});
}

function choose(frm) {
	const team = frm.doc.name;
	let sales = [];
	const dialog = new frappe.ui.Dialog({
		title: __("Delete test data of {0}", [text(frm.doc.team_name)]),
		size: "extra-large",
		fields: [
			{ fieldtype: "HTML", fieldname: "warning", options: `<div class="alert alert-warning">${__("Real sales can be in this list too. Look at each one before you tick it.")}</div>` },
			{ fieldtype: "Section Break", label: __("Sales") },
			{ fieldtype: "Date", fieldname: "start", label: __("From"), change: find },
			{ fieldtype: "Column Break" },
			{ fieldtype: "Date", fieldname: "end", label: __("To"), change: find },
			{ fieldtype: "Column Break" },
			{ fieldtype: "Select", fieldname: "person", label: __("Sold by"), change: find },
			{ fieldtype: "Column Break" },
			{ fieldtype: "Select", fieldname: "status", label: __("Status"), options: ["", "Paid", "Unpaid", "Open"], change: find },
			{ fieldtype: "Section Break" },
			{ fieldtype: "HTML", fieldname: "list" },
			{ fieldtype: "Section Break", label: __("Also delete") },
			{ fieldtype: "Check", fieldname: "item", label: __("Items that no remaining sale has") },
			{ fieldtype: "Check", fieldname: "customer", label: __("Customers with no remaining sale") },
			{ fieldtype: "Column Break" },
			{ fieldtype: "Check", fieldname: "method", label: __("Payment methods that no remaining sale used") },
			{ fieldtype: "Check", fieldname: "stock", label: __("All stock counts, so stock starts again") },
		],
		primary_action_label: __("Next"),
		primary_action: () => next(),
		secondary_action_label: __("Delete the whole shop"),
		secondary_action: () => { dialog.hide(); whole_shop(frm); },
	});
	const list = dialog.fields_dict.list.$wrapper;
	const ticked = () => sales.filter((s) => list.find(`input[data-id="${CSS.escape(s.id)}"]`).prop("checked"));
	const day = (date, days = 0) => { const [y, m, d] = date.split("-").map(Number); return new Date(y, m - 1, d + days).getTime(); };

	let asked = 0;
	async function find() {
		const v = dialog.get_values(true) || {};
		const mine = ++asked;
		const found = await call("find_sales", { team, start: v.start ? day(v.start) : null, end: v.end ? day(v.end, 1) : null, person: v.person || null, status: v.status || null });
		if (mine !== asked) return;
		sales = found.sales;
		if (dialog.fields_dict.person.df.options === undefined) dialog.set_df_property("person", "options", ["", ...found.people]);
		const more = found.count > sales.length ? `<p class="text-danger">${__("Only the newest {0} of {1} are shown. Choose a shorter period to see the others.", [sales.length, found.count])}</p>` : "";
		list.html(sales.length ? `${more}
			<div style="max-height: 40vh; overflow: auto"><table class="table table-sm">
				<thead><tr><th><input type="checkbox" class="all" aria-label="${__("Tick all")}"></th><th>${__("Time")}</th><th>${__("Sold by")}</th><th>${__("Customer")}</th><th>${__("Items")}</th><th>${__("Status")}</th><th class="text-right">${__("Total")}</th></tr></thead>
				<tbody>${sales.map((s) => `<tr><td><input type="checkbox" data-id="${text(s.id)}" aria-label="${text(s.items)}"></td><td class="text-nowrap">${new Date(s.at).toLocaleString()}</td><td>${text(s.person)}</td><td>${text(s.customer)}</td><td>${text(s.items)}</td><td>${text(s.status)}</td><td class="text-right">${money(s.total)}</td></tr>`).join("")}</tbody>
			</table></div><p class="picked text-muted"></p>` : `<p class="text-muted">${__("No sales fit.")}</p>`);
		list.find(".all").on("change", (e) => { list.find("input[data-id]").prop("checked", e.target.checked); count(); });
		list.find("input[data-id]").on("change", count);
		count();
	}

	function count() {
		const chosen = ticked();
		list.find(".picked").text(__("{0} of {1} ticked, {2}", [chosen.length, sales.length, money(chosen.reduce((sum, s) => sum + s.total, 0))]));
	}

	async function next() {
		const v = dialog.get_values(true) || {};
		const args = {
			team,
			sales: JSON.stringify(Object.fromEntries(ticked().map((s) => [s.id, s.rev]))),
			kinds: JSON.stringify(["item", "customer", "method", "stock"].filter((kind) => v[kind])),
		};
		const plan = await call("preview", args);
		if (!plan.count) return frappe.msgprint(__("Tick what to delete first."));
		const notes = [__("It disappears from every phone of this shop. A copy stays here, under Deleted data, and can be put back.")];
		if (plan.names.length) notes.push(__("Items, customers and payment methods that go: {0}.", [plan.names.join(", ")]));
		if (plan.erpnext) notes.push(__("This shop sends its sales to ERPNext. The invoices and payments of these sales are cancelled there."));
		if (plan.changed) notes.push(__("{0} of the ticked sales changed since you opened the list and are left alone.", [plan.changed]));
		confirm_with_name(frm, __("Delete {0}?", [plan.what]), notes, __("Delete"), async (confirm) => {
			await call("delete", { ...args, confirm });
			dialog.hide();
			frappe.show_alert({ message: __("Deleted. Phones follow within seconds."), indicator: "green" });
			frm.reload_doc();
		});
	}

	dialog.show();
	find();
}

function whole_shop(frm) {
	confirm_with_name(frm, __("Delete the whole shop?"), [
		__("All its phones stop sharing at once. They keep the sales they already have, but nothing new is saved here."),
		__("A copy stays here, under Mii Deletion, and can be put back. What ERPNext already has stays there."),
	], __("Delete the whole shop"), async (confirm) => {
		await call("delete_shop", { team: frm.doc.name, confirm });
		frm.reload_doc();
	});
}

function confirm_with_name(frm, title, notes, label, action) {
	const dialog = new frappe.ui.Dialog({
		title: __("Are you sure?"),
		fields: [
			{ fieldtype: "HTML", fieldname: "warning", options: `<div class="alert alert-danger"><b>${text(title)}</b>${notes.map((n) => `<p class="mb-0 mt-2">${text(n)}</p>`).join("")}</div>` },
			{ fieldtype: "Data", fieldname: "confirm", label: __("Type the shop's name to confirm: {0}", [text(frm.doc.team_name)]), reqd: 1 },
		],
		primary_action_label: label,
		primary_action: async ({ confirm }) => { await action(confirm); dialog.hide(); },
	});
	dialog.get_primary_btn().removeClass("btn-primary").addClass("btn-danger");
	dialog.show();
}
