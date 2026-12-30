# Requirements

The requirements specified for Voucherie are listed below. Requirements added later are marked as such. "Shall" denotes a mandatory requirement.

## 1. Purpose

An Android phone app for managing coupons and vouchers shall be provided. Two problems are to be solved:

- Coupons are forgotten until they have expired.
- Codes needed for redemption are not at hand in the store.

## 2. Functional requirements

### 2.1 Coupons

| ID | Requirement |
|---|---|
| C-1 | Coupons shall be entered with a name (store or place) and a description. |
| C-2 | An amount of money and an expiration date shall be optional. |
| C-3 | The code shall be stored either as an image (QR code or bar code) or as text (code or password). |
| C-4 | Coupons shall be editable, for example to correct spelling or to reduce the amount after partial redemption. |
| C-5 | Coupons shall be deletable once redeemed. |
| C-6 | *Added later:* The most common currencies of Western Europe and America shall be offered for selection. Any other currency shall remain enterable by hand. |
| C-7 | *Added later:* A discount in percent shall be selectable instead of a currency. Percentages shall be displayed as integers. |

### 2.2 Code capture

| ID | Requirement |
|---|---|
| P-1 | QR codes and bar codes shall be photographed with the phone's camera. |
| P-2 | The picture shall be cropped to the desired area. |
| P-3 | The picture shall be slightly adjustable (image optimisation) and stored with the coupon. |

### 2.3 Documents (added later)

| ID | Requirement |
|---|---|
| F-1 | A file, such as an image, a PDF or another document, shall be attachable to a coupon, in addition to photographs. |
| F-2 | One document per coupon shall be sufficient for the time being. |

### 2.4 Automatic reading (added later)

| ID | Requirement |
|---|---|
| A-1 | When a coupon is added, taking a picture of the whole coupon shall be offered. |
| A-2 | Name, description, expiration date and, where possible, the code (QR code, bar code or text) shall be extracted by image recognition. |
| A-3 | The form shall be prefilled with the extracted values, and all of them shall remain editable. |

### 2.5 Code display

| ID | Requirement |
|---|---|
| D-1 | The screen shall be set to full brightness while a code or image is displayed. |
| D-2 | The displayed image shall be resizable to suit the code reader. |

### 2.6 Overview

| ID | Requirement |
|---|---|
| O-1 | The list of all coupons shall be shown when the app is opened. |
| O-2 | Folders shall be available for grouping coupons. |
| O-3 | Titles and descriptions shall be searchable; all texts shall be searched by default. |
| O-4 | Sorting by name, amount and expiration date shall be supported. |
| O-5 | *Added later:* A compact list showing only store, validity and amount shall be available. It may be switched on and off. |

### 2.7 Notifications

| ID | Requirement |
|---|---|
| N-1 | A notification shall be posted two weeks before expiration, and another two days before. |
| N-2 | The notification times shall be customisable. |

### 2.8 Sharing

| ID | Requirement |
|---|---|
| S-1 | Groups shall be created, and users shall be added to them. |
| S-2 | Coupons shall be assigned to groups and thereby shared with their members. |
| S-3 | Sharing between separate Android phones shall be supported. |

### 2.9 Language (added later)

| ID | Requirement |
|---|---|
| L-1 | The app shall be available in English and German. |
| L-2 | The language of the operating system shall be used, unless another one is chosen in the settings. |

## 3. Data protection

| ID | Requirement |
|---|---|
| X-1 | Data protection shall be treated with the highest priority, since coupons may represent real money. |
| X-2 | *Added later:* Accounts shall require only an e-mail address and a password. No recovery code shall be needed. |
| X-3 | *Added later:* A forgotten password shall be resettable by means of a link sent by e-mail, without loss of coupons, while the data remain reasonably secure. |
| X-4 | *Added later:* Data shall remain accessible at all times. Updates of the app and of the server may translate data, but shall never destroy or invalidate them. |

The implementation is described in [SECURITY.md](SECURITY.md).

## 4. Hosting

| ID | Requirement |
|---|---|
| H-1 | Shared data shall be stored online. |
| H-2 | If no free, protected storage is available, an existing web server may be used (FTP folder, MySQL, PHP). |

## 5. Publication (added later)

| ID | Requirement |
|---|---|
| V-1 | The app shall be available to everyone through the releases on GitHub. |
| V-2 | Accounts shall be deletable in the app and, in a browser. |
| V-3 | Pull requests shall be validated, and releases shall be produced automatically. |
| V-4 | The app shall update itself when a new version is released. This may be switched off by the user. |
| V-5 | An update shall not interrupt the use of the app or discard unsaved input. |
