app_name = "mii"
app_title = "Mii POS"
app_publisher = "Adam Dawoodjee"
app_description = "A till on your phone that works offline and shares its sales with ERPNext."
app_email = "adam.dawoodjee+mii@gmail.com"
app_license = "gpl-3.0"

after_install = "mii.plans.first_plans"

scheduler_events = {"cron": {"*/5 * * * *": ["mii.erpnext.send_all"]}}

page_renderer = ["mii.pages.PhoneApp"]
