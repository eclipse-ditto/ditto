---
title: Explorer UI
tags: [getting_started]
keywords: ui, sandbox, demo, trial
permalink: user-interface.html
topnav: topnav
---

The Explorer UI is a browser-based tool for managing Things, Policies, and Connections in any Ditto instance -- no code required.

{% include callout.html content="**TL;DR**: Open the [Explorer UI](https://eclipse-ditto.github.io/ditto/index.html?primaryEnvironmentName=ditto_sandbox){:target='_blank'} in your browser to start exploring digital twins immediately. You can also run it locally via Docker." type="primary" %}

{% include image.html file="pages/ui/screenshot_introduction.png" alt="UI example screenshot" caption="Ditto Explorer UI" max-width=800 url="https://eclipse-ditto.github.io/ditto/index.html?primaryEnvironmentName=ditto_sandbox" %}

## Overview

The Explorer UI gives you a visual interface to:

* Browse, create, update, and delete Things
* Inspect and manage Policies
* Configure and monitor Connections
* Send messages to Things and Features
* Search Things using RQL filters, optionally restricted to selected namespaces

You can connect the UI to different Ditto instances (local, sandbox, staging, production) and switch between them instantly.

## Getting started

### Use the hosted version

Open the Explorer UI online, pre-configured for the Ditto sandbox:

[https://eclipse-ditto.github.io/ditto/index.html?primaryEnvironmentName=ditto_sandbox](https://eclipse-ditto.github.io/ditto/index.html?primaryEnvironmentName=ditto_sandbox){:target="_blank"}

### Run locally with Docker

```bash
# Latest released version:
docker run -p 8088:8080 eclipse/ditto-ui

# Latest nightly build:
docker run -p 8088:8080 eclipse/ditto-ui:nightly
```

Then open `http://localhost:8088` in your browser.

## Configuration

### Environments

You configure different Ditto instances as "Environments" and switch between them using the dropdown in the upper right corner.

{% include image.html file="pages/ui/screenshot_select_environment.png" alt="Screenshot how to select an environment" caption="Select a new environment" max-width=400 %}

#### Create a new environment

Specify:
* A unique name
* The API URI to reach Ditto
* The Ditto major version (2 or 3)

{% include image.html file="pages/ui/screenshot_add_environment.png" alt="Screenshot how to add an environment" caption="Create a new environment" max-width=800 %}

Environments are stored in your browser's local storage. You can also edit them in the "Environments" tab.

#### Dark mode

Each environment configures the theme of the UI with the "Theme" setting in the "Environments" tab (or the `theme`
field of the environment JSON):

| Theme            | Description                                                                        |
|------------------|------------------------------------------------------------------------------------|
| `auto` (default) | Follows the light/dark setting of the operating system, also when it changes later |
| `light`          | Always uses the light theme                                                        |
| `dark`           | Always uses the dark theme                                                         |

The theme of the selected environment is applied, so you can e.g. use a dark theme to distinguish a production
environment from others. A `theme` provided by environments loaded via `environmentsURL` is only a default:
the theme chosen in your browser takes precedence.

#### Control environments via URL parameters

| URL query parameter | Description |
|---------------------|-------------|
| `primaryEnvironmentName` | Name of the environment to select by default |
| `environmentsURL` | URL to a JSON file with environment configurations |
| `namespaces` | Comma separated namespaces to restrict the Things search to; namespaces not yet configured are added to the namespaces picker |

Example:

```
https://<ditto-hostname>/ui/?environmentsURL=/ui-environments.json&primaryEnvironmentName=dev
```

#### Restrictions for `environmentsURL`

Environments contain the Ditto API URI and the OIDC (SSO) provider configuration. Whoever controls the loaded file
therefore controls where the UI sends the user's credentials and tokens. To prevent crafted links from taking over
users' sessions, the UI only loads environments via `environmentsURL`:

* from the **same origin** the UI is served from (e.g. `/ui-environments.json`), and
* never from paths containing `/api/` or `/ws/`, as the Ditto API serves JSON written by its users there,
* only via `http` or `https` (e.g. no `data:` URLs).

Environments may additionally be loaded from other origins listed in an optional `ui-config.json` file, served next to
the UI's `index.html` (e.g. `https://<ditto-hostname>/ui/ui-config.json`):

```json
{
  "environmentsURL": {
    "allowedOrigins": ["https://config.example.com"]
  }
}
```

{% include warning.html content="Only add origins whose content you fully trust: anyone who can place a file on an
allowed origin can take over the sessions of users opening a crafted UI link. `*` accepts environments from any
origin and makes the UI vulnerable to exactly that." %}

When deploying with the Helm chart, configure the allowed origins via `dittoui.environmentsURL.allowedOrigins`. The
same `ui-config.json` is also applied to the Swagger UI, which reads the OIDC configuration from environments as well.

If you opened a UI link containing an `environmentsURL` from an untrusted source with an earlier Ditto version, remove
the environments stored in your browser (in the UI's "Environments" tab, or by clearing the site data of the UI)
and log out from your identity provider.

### Environment configuration reference

Each environment is defined with the following structure:

```ts
type Environment = {
    api_uri: string,
    ditto_version: number,
    disablePolicies?: boolean,
    disableConnections?: boolean,
    disableOperations?: boolean,
    theme?: 'auto' | 'light' | 'dark',
    authSettings?: AuthSettings,
    searchNamespaces?: string,
    selectedSearchNamespaces?: string[],
    messageTemplates?: any,
    fieldList?: FieldListItem[],
    filterList?: string[],
    pinnedThings?: string[],
    recentPolicyIds?: string[],
}
```

#### Authentication type definitions

```ts
type AuthSettings = {
    main: MainAuthSettings,       // settings for things+policies access
    devops: CommonAuthSettings,   // settings for connections+operations access
    oidc: Record<string, OidcProviderConfiguration> // shared OIDC provider configs, keyed by provider name
}

type CommonAuthSettings = {
    method: AuthMethod,           // active authentication method
    oidc: OidcAuthSettings,       // SSO (OIDC) settings
    bearer: BearerAuthSettings,   // manual Bearer token settings
    basic: BasicAuthSettings,     // Basic Auth settings
}

type MainAuthSettings = CommonAuthSettings & {
    pre: PreAuthSettings          // pre-authenticated settings (main context only)
}

// extends UserManagerSettings from 'oidc-client-ts'
type OidcProviderConfiguration = UserManagerSettings & {
    displayName: string,          // label shown in the OIDC provider dropdown
    extractBearerTokenFrom: string // field from the /token response to use as Bearer token ("access_token" or "id_token")
}

enum AuthMethod {
    oidc = 'oidc',
    basic = 'basic',
    bearer = 'bearer',
    pre = 'pre'
}

type OidcAuthSettings = {
    enabled: boolean,             // show the OIDC section in the Authorize popup
    defaultProvider: string | null, // must match a key in AuthSettings.oidc
    autoSso: boolean,             // automatically start SSO when the Authorize popup opens
    provider?: string             // currently chosen provider (user-changeable)
}

type BasicAuthSettings = {
    enabled: boolean,             // show the Basic Auth section
    defaultUsernamePassword: string | null // pre-filled "user:pass"
}

type BearerAuthSettings = {
    enabled: boolean              // show the Bearer Auth section
}

type PreAuthSettings = {
    enabled: boolean,             // show the Pre-Authenticated section
    defaultDittoPreAuthenticatedUsername: string | null, // pre-filled username
    dittoPreAuthenticatedUsername?: string // cached username
}
```

### Example environment JSON

```json
{
  "local_ditto": {
    "api_uri": "http://localhost:8080",
    "ditto_version": 3,
    "authSettings": {
      "main": {
        "method": "basic",
        "oidc": { "enabled": false },
        "basic": {
          "enabled": true,
          "defaultUsernamePassword": "ditto:ditto"
        },
        "bearer": { "enabled": true },
        "pre": { "enabled": false }
      },
      "devops": {
        "method": "basic",
        "oidc": { "enabled": false },
        "basic": {
          "enabled": true,
          "defaultUsernamePassword": "devops:foobar"
        },
        "bearer": { "enabled": true }
      },
      "oidc": {}
    }
  },
  "local_ditto_ide": {
    "api_uri": "http://localhost:8080",
    "ditto_version": 3,
    "authSettings": {
      "main": {
        "method": "pre",
        "oidc": { "enabled": false },
        "basic": {
          "enabled": true,
          "defaultUsernamePassword": null
        },
        "bearer": { "enabled": true },
        "pre": {
          "enabled": false,
          "defaultDittoPreAuthenticatedUsername": "pre:ditto"
        }
      },
      "devops": {
        "method": "basic",
        "oidc": { "enabled": false },
        "basic": {
          "enabled": true,
          "defaultUsernamePassword": "devops:foobar"
        },
        "bearer": { "enabled": true }
      },
      "oidc": {}
    }
  },
  "ditto_sandbox": {
    "api_uri": "https://ditto.eclipseprojects.io",
    "ditto_version": 3,
    "disableConnections": true,
    "disableOperations": true,
    "authSettings": {
      "main": {
        "method": "basic",
        "oidc": {
          "enabled": true,
          "defaultProvider": "fake"
        },
        "basic": {
          "enabled": true,
          "defaultUsernamePassword": "ditto:ditto"
        },
        "bearer": { "enabled": true },
        "pre": { "enabled": false }
      },
      "devops": {
        "method": "basic",
        "oidc": { "enabled": false },
        "basic": { "enabled": false },
        "bearer": { "enabled": false }
      },
      "oidc": {}
    }
  },
  "oidc_example": {
    "api_uri": "http://localhost:8080",
    "ditto_version": 3,
    "authSettings": {
      "main": {
        "method": "oidc",
        "oidc": {
          "enabled": true,
          "defaultProvider": "fake",
          "autoSso": true
        },
        "basic": {
          "enabled": false,
          "defaultUsernamePassword": null
        },
        "bearer": { "enabled": true },
        "pre": {
          "enabled": false,
          "defaultDittoPreAuthenticatedUsername": null
        }
      },
      "devops": {
        "method": "oidc",
        "oidc": {
          "enabled": true,
          "defaultProvider": "fake",
          "autoSso": true
        },
        "basic": {
          "enabled": false,
          "defaultUsernamePassword": null
        },
        "bearer": { "enabled": true }
      },
      "oidc": {
        "providers": {
          "fake": {
            "displayName": "Fake IDP to test",
            "extractBearerTokenFrom": "access_token",
            "authority": "http://localhost:9900/fake",
            "client_id": "some-client-id",
            "redirect_uri": "http://localhost:8000",
            "post_logout_redirect_uri": "http://localhost:8000",
            "response_type": "code",
            "scope": "openid"
          }
        }
      }
    }
  }
}
```

### Authentication methods

The UI supports these authentication methods for both the "main" (Things/Policies) and "devops" (Connections/Operations) contexts:

| Method | Description |
|--------|-------------|
| `basic` | HTTP Basic Auth with username and password |
| `bearer` | Manually provided Bearer token |
| `oidc` | OpenID Connect / SSO via a configured provider |
| `pre` | Pre-authenticated username (main context only) |

## Authorization

To access the REST API of your selected Ditto instance, click "Authorize" and provide valid credentials for your chosen authentication method.

### OpenID Connect configuration

The UI uses the [oidc-client-ts](https://authts.github.io/oidc-client-ts/) library. Configure OIDC providers in your environment's `authSettings.oidc.providers` section. Refer to the [oidc-client-ts documentation](https://authts.github.io/oidc-client-ts/) for all available [UserManagerSettings](https://authts.github.io/oidc-client-ts/interfaces/UserManagerSettings.html) options.

### Silent token refresh

The UI supports automatic silent token refresh to keep sessions alive without re-authentication. Your OIDC provider must support:
* `offline_access` scope for refresh tokens
* `refresh_token` grant type

Configure it in your OIDC provider settings:

```json
{
  "oidc": {
    "providers": {
      "your-provider": {
        "displayName": "Your OIDC Provider",
        "extractBearerTokenFrom": "access_token",
        "authority": "https://your-oidc-provider.com",
        "client_id": "your-client-id",
        "redirect_uri": "https://your-ditto-ui.com",
        "post_logout_redirect_uri": "https://your-ditto-ui.com",
        "silent_redirect_uri": "https://your-ditto-ui.com/silent-callback.html",
        "response_type": "code",
        "scope": "openid groups email offline_access",
        "automaticSilentRenew": true
      }
    }
  }
}
```

Set `post_logout_redirect_uri` to point back to your UI so users return to the application after logout. The silent refresh callback HTML page must be served at the path configured in `silent_redirect_uri` (e.g., `/silent-callback.html`).

## Further reading

* [HTTP API documentation](http-api-doc.html) -- full API reference
* [Authentication](basic-auth.html) -- authentication mechanisms in Ditto
