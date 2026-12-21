/*
 * Claim actions of a build summary and of a test table row.
 *
 * The forms are rendered by the server inside <template data-claim-dialog="..."> elements, next to the buttons that
 * open them (the closest .claim-actions-root). Opening one clones the form into a Jenkins dialog, which removes it
 * from the page again when it is closed, so every opening starts from the state rendered by the server.
 */
(function () {
    "use strict";

    function openDialog(button) {
        var root = button.closest(".claim-actions-root");
        var template = root && root.querySelector("template[data-claim-dialog='" + button.dataset.claimDialog + "']");
        if (!template || !template.content.firstElementChild) {
            console.error("Claim dialog not found next to the button.");
            return;
        }
        var content = template.content.firstElementChild.cloneNode(true);
        var shown = dialog.modal(content, {
            title: button.dataset.claimTitle,
            minWidth: "min(600px, 100vw)",
            maxWidth: "min(800px, 100vw)",
        });
        // closing the dialog rejects the returned promise, which is not an error here
        if (shown && shown.catch) {
            shown.catch(function () {});
        }
        Behaviour.applySubtree(content, true);
    }

    function showError(select) {
        var description = select.closest("form").querySelector("textarea[name='errordesc']");
        claimBuildAction.getReason(select.value, function (content) {
            description.textContent = content.responseObject();
            description.value = content.responseObject();
        });
    }

    Behaviour.specify("button.claim-open-dialog", "AbstractClaimBuildAction_open-dialog", 0, function (element) {
        element.addEventListener("click", function (event) {
            event.preventDefault();
            openDialog(element);
        });
    });

    Behaviour.specify("button.claim-dialog-cancel", "AbstractClaimBuildAction_cancel-dialog", 0, function (element) {
        element.addEventListener("click", function () {
            // the dialog closes and removes itself on "cancel", like for Escape or a click outside of it
            element.closest("dialog").dispatchEvent(new Event("cancel"));
        });
    });

    Behaviour.specify(".claim-bfa-display-error", "AbstractClaimBuildAction_display-bfa-error", 0, function (element) {
        element.addEventListener("change", function () {
            showError(element);
        });
    });
})();
