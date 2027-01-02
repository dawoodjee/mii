app_name = "mii"
app_title = "Mii POS"
app_publisher = "Adam Dawoodjee"
app_description = "A till on your phone that works offline and shares its sales with ERPNext."
app_email = "adam.dawoodjee+mii@gmail.com"
app_license = "gpl-3.0"

after_install = "mii.plans.first_plans"

scheduler_events = {"cron": {"*/5 * * * *": ["mii.erpnext.send_all", "mii.fi.send_all"]}, "daily": ["mii.api.delete_old_reports"]}

# The management app is one of the tiles after signing in.
add_to_apps_screen = [{"name": "mii", "logo": "/manage/icon.png", "title": "Mii Manage", "route": "/manage", "has_permission": "mii.office.may_manage"}]

page_renderer = ["mii.pages.PhoneApp", "mii.pages.ManageApp", "mii.pages.SharedReport"]
