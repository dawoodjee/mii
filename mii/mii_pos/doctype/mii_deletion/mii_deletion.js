// Something that was deleted from a shop: put it back, or let go of the copy.
frappe.ui.form.on("Mii Deletion", {
	refresh(frm) {
		if (frm.doc.status !== "Can be put back") return;
		frm.add_custom_button(__("Put back"), () => {
			frappe.confirm(__("Put this back, here and on every phone of the shop?"), async () => {
				await frappe.call({ method: "mii.manage.put_back", args: { deletion: frm.doc.name }, freeze: true });
				frm.reload_doc();
			});
		});
		frm.add_custom_button(__("Delete for good"), () => {
			frappe.prompt(
				[
					{ fieldtype: "HTML", options: `<div class="alert alert-danger">${__("The copy is erased. This cannot be undone.")}</div>` },
					{ fieldtype: "Data", fieldname: "confirm", label: __("Type the shop's name to confirm"), reqd: 1 },
				],
				async ({ confirm }) => {
					await frappe.call({ method: "mii.manage.delete_for_good", args: { deletion: frm.doc.name, confirm }, freeze: true });
					if (frm.doc.whole_shop) frappe.set_route("List", "Mii Team");
					else frm.reload_doc();
				},
				__("Delete for good"),
				__("Delete for good"),
			);
		});
	},
});
