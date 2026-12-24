Behaviour.specify(
    "input.infisical-load-all-checkbox",
    "infisical-load-all",
    0,
    function (checkbox) {
        function update() {
            var scope = checkbox.closest(".repeated-chunk") || checkbox.closest("form") || document;
            var container = scope.querySelector(".infisical-secret-values-container");
            if (!container) {
                return;
            }
            var hide = checkbox.checked;
            container.style.display = hide ? "none" : "";
            if (hide) {
                container.setAttribute("field-disabled", "true");
            } else {
                container.removeAttribute("field-disabled");
            }
            var named = container.querySelectorAll("[name], .repeated-chunk");
            for (var j = 0; j < named.length; j++) {
                if (hide) {
                    named[j].setAttribute("field-disabled", "true");
                } else {
                    named[j].removeAttribute("field-disabled");
                }
            }
            var controls = container.querySelectorAll("input, select, textarea, button");
            for (var i = 0; i < controls.length; i++) {
                if (hide) {
                    if (!controls[i].disabled) {
                        controls[i].disabled = true;
                        controls[i].setAttribute("data-infisical-disabled", "true");
                    }
                } else if (controls[i].hasAttribute("data-infisical-disabled")) {
                    controls[i].disabled = false;
                    controls[i].removeAttribute("data-infisical-disabled");
                }
            }
        }

        checkbox.addEventListener("change", update);
        update();
    }
);
