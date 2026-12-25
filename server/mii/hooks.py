app_name = "mii"
app_title = "Mii POS"
app_publisher = "Adam Dawoodjee"
app_description = "Lets the phones of one shop share their sales in Mii POS."
app_email = "hello@example.com"
app_license = "Proprietary"

scheduler_events = {"cron": {"*/5 * * * *": ["mii.erpnext.send_all"]}}

page_renderer = ["mii.pages.PhoneApp"]
