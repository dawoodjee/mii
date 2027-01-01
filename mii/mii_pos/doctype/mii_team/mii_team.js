// The shop's page on the server: let a phone in, or go on to Mii Settings to delete data.
frappe.ui.form.on("Mii Team", {
	refresh(frm) {
		if (frm.doc.removed) {
			frm.set_intro(__("This shop is deleted. Open Mii Deletion to put it back."), "red");
			return;
		}
		frm.add_custom_button(__("Let a new phone in"), async () => {
			const { code } = (await frappe.call({ method: "mii.manage.join_code", args: { team: frm.doc.name }, freeze: true })).message;
			frappe.msgprint({
				title: __("Let a new phone in"),
				message: `<p style="font-size: 32px; font-weight: 700; letter-spacing: 2px">${code.slice(0, 4)} ${code.slice(4)}</p>
					<p>${__("On the phone, open Mii POS, then More, then Join with a code. The code works once, for 10 minutes. The phone then gets all the items and sales of this shop.")}</p>`,
			});
		});
		if (frm.doc.plan && frm.doc.analysed !== "Everything") {
			if (!frm.doc.paid_until) frm.set_intro(__("This shop chose {0} and has not paid yet. Nothing of it is analysed.", [frm.doc.plan]), "orange");
			frm.add_custom_button(__("Record a payment"), () => frappe.prompt(
				{ fieldname: "until", fieldtype: "Date", label: __("Paid until"), description: __("Leave it empty for a price that is paid once.") },
				async ({ until }) => { await frappe.call({ method: "mii.plans.paid", args: { team: frm.doc.name, until } }); frm.reload_doc(); },
				__("Record a payment")));
		}
		frm.add_custom_button(frm.doc.email_stopped ? __("Let it e-mail bills again") : __("Stop its e-mail"), async () => {
			await frappe.call({ method: "mii.manage.stop_email", args: { team: frm.doc.name, on: frm.doc.email_stopped ? 0 : 1 }, freeze: true });
			frm.reload_doc();
		});
		frm.add_custom_button(__("Delete data"), () => {
			frappe.route_options = { team: frm.doc.name };
			frappe.set_route("Form", "Mii Settings");
		});
	},
});
